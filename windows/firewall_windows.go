package main

import (
	"context"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

// Phones connect to this PC, which Windows's firewall allows once the user has said so. Windows asks by itself when a program
// without a rule starts to listen, and keeps the answer as a rule, a “no” as well. A rule can also be added with netsh, but
// some security software stops that command without a word.

const firewallKey = `SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy`

// firewallRules are those of all programs.
func firewallRules() (rules []string, ok bool) {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, firewallKey+`\FirewallRules`, registry.QUERY_VALUE)
	if err != nil {
		return nil, false // another firewall, or none
	}
	defer k.Close()
	names, _ := k.ReadValueNames(0)
	for _, n := range names {
		if v, _, err := k.GetStringValue(n); err == nil {
			rules = append(rules, v)
		}
	}
	return rules, true
}

// watchFirewall calls changed whenever a rule is different, for example because the user has answered Windows's question.
func watchFirewall(changed func()) {
	const values = 0x4
	for {
		k, err := registry.OpenKey(registry.LOCAL_MACHINE, firewallKey+`\FirewallRules`, registry.NOTIFY)
		if err != nil {
			return
		}
		err = windows.RegNotifyChangeKeyValue(windows.Handle(k), false, values, 0, false)
		k.Close()
		if err != nil {
			return
		}
		time.Sleep(300 * time.Millisecond) // they often change several at once
		changed()
	}
}

// firewallBlocks tells whether Windows's firewall keeps phones from connecting to this PC, in one of the networks it is in now.
func firewallBlocks() bool {
	rules, ok := firewallRules()
	return ok && slices.ContainsFunc(networkKinds(), func(network string) bool {
		return firewallSays(network, "EnableFirewall") && !allowed(rules, ownPath(), network)
	})
}

// firewallSays reads a setting for one kind of network.
func firewallSays(network, setting string) bool {
	name := map[string]string{"Public": "PublicProfile", "Private": "StandardProfile", "Domain": "DomainProfile"}[network]
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, firewallKey+`\`+name, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	on, _, err := k.GetIntegerValue(setting)
	return err == nil && on == 1
}

type firewallRule struct {
	allows, everyPort bool
	networks          []string // none: all of them
}

// rulesFor are those about connections to a program.
func rulesFor(rules []string, program string) (all []firewallRule) {
	for _, r := range rules {
		is := map[string][]string{}
		for _, part := range strings.Split(r, "|") {
			if name, v, ok := strings.Cut(part, "="); ok {
				is[name] = append(is[name], v)
			}
		}
		one := func(name string) string {
			if len(is[name]) == 0 {
				return ""
			}
			return is[name][0]
		}
		if one("Active") != "TRUE" || one("Dir") != "In" || !strings.EqualFold(expanded(one("App")), program) {
			continue
		}
		if p := one("Protocol"); p == "" || p == "6" {
			all = append(all, firewallRule{one("Action") == "Allow", one("LPort") == "", is["Profile"]})
		}
	}
	return all
}

// allowed: a rule lets others connect to the program in this kind of network, and none forbids it.
func allowed(rules []string, program, network string) bool {
	yes := false
	for _, r := range rulesFor(rules, program) {
		if len(r.networks) > 0 && !slices.Contains(r.networks, network) {
			continue
		}
		if !r.allows {
			return false
		}
		yes = yes || r.everyPort
	}
	return yes
}

// forbidden: a rule keeps others from connecting to the program, in whatever network.
func forbidden(rules []string, program string) bool {
	return slices.ContainsFunc(rulesFor(rules, program), func(r firewallRule) bool { return !r.allows })
}

func expanded(path string) string {
	if s, err := registry.ExpandString(path); err == nil {
		return s
	}
	return path
}

// allowFirewall is for the user who wants phones to reach this PC. Windows asks about a program only while there is no rule for
// it; otherwise an administrator has to change that.
func (u *ui) allowFirewall() {
	go func() {
		rules, _ := firewallRules()
		silent := slices.ContainsFunc(networkKinds(), func(n string) bool { return firewallSays(n, "DisableNotifications") })
		if len(rulesFor(rules, ownPath())) == 0 && !silent && !u.restarted {
			u.letWindowsAsk(true)
			return
		}
		const hidden = 0
		if err := windows.ShellExecute(0, text16("runas"), text16(ownPath()), text16("--allow-firewall"), nil, hidden); err != nil {
			note("the firewall stays as it is: %v", err)
			return
		}
		time.Sleep(netshPatience + 3*time.Second)
		if rules, _ = firewallRules(); len(rulesFor(rules, ownPath())) == 0 {
			u.letWindowsAsk(false)
		}
	}()
}

// letWindowsAsk listens once more, for which Windows asks the user. If it doesn't, it does for a Relay that has just started.
func (u *ui) letWindowsAsk(restart bool) {
	l, err := net.Listen("tcp", openAt)
	if err != nil {
		note("can't listen for the firewall's question: %v", err)
		return
	}
	time.AfterFunc(time.Minute, func() { l.Close() })
	time.Sleep(3 * time.Second)
	// Windows adds rules as soon as it asks, and changes them with the answer.
	rules, _ := firewallRules()
	asks := len(rulesFor(rules, ownPath())) > 0
	note("Windows asks about the firewall: %v", asks)
	if asks || !restart {
		return
	}
	onMain(func() {
		if a := u.app; len(a.receivingLines())+len(a.sender.activity()) == 0 && a.request == nil {
			u.startAgain()
		}
	})
}

const netshPatience = 8 * time.Second

// allowInFirewall needs an administrator. An earlier “no” to Windows's question is a rule, too, and would win. A “yes” stays.
func allowInFirewall() error {
	run := func(args ...string) error {
		limit, end := context.WithTimeout(context.Background(), netshPatience/2)
		defer end()
		c := exec.CommandContext(limit, filepath.Join(os.Getenv("SystemRoot"), "System32", "netsh.exe"), append([]string{"advfirewall", "firewall"}, args...)...)
		c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		return c.Run()
	}
	rules, _ := firewallRules()
	if forbidden(rules, ownPath()) {
		run("delete", "rule", "name=all", "dir=in", "program="+ownPath())
	} else if !firewallBlocks() {
		return nil
	}
	return run("add", "rule", "name=Relay", "dir=in", "action=allow", "program="+ownPath(), "protocol=TCP", "profile=any", "enable=yes")
}
