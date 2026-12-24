package main

import (
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"sync"
)

// settings is what Relay remembers, in one file that belongs to this Windows account. Keys in it are encrypted for the account.
type settings struct {
	mu   sync.Mutex
	path string
	kept keptSettings
}

type keptSettings struct {
	PairingKey []byte `json:"pairingKey,omitempty"`
	PhoneName  string `json:"phoneName,omitempty"`
	// ID is random; it lets a phone recognize this PC again under another name or address.
	ID string `json:"id"`
	// NotReceiving: other phones can't ask to send files.
	NotReceiving bool `json:"notReceiving,omitempty"`
	// Pictures: new screenshots and copied pictures go to the phone as well.
	Pictures bool `json:"pictures,omitempty"`
	// Senders are phones the user chose to always accept, by the id of the key.
	Senders map[string]keptPhone `json:"senders,omitempty"`
	// Receivers are phones that always accept this PC, by the id they announce.
	Receivers map[string]keptPhone `json:"receivers,omitempty"`
	// Greeted: the user has seen where Relay's icon is.
	Greeted bool `json:"greeted,omitempty"`
}

type keptPhone struct {
	Key  []byte `json:"key"`
	Name string `json:"name"`
}

func openSettings(folder string) *settings {
	s := &settings{path: filepath.Join(folder, "settings.json")}
	b, err := os.ReadFile(s.path)
	if err == nil && json.Unmarshal(b, &s.kept) != nil {
		note("the settings can't be read, so they start anew")
		s.kept = keptSettings{}
	}
	if id, err := hex.DecodeString(s.kept.ID); err != nil || len(id) != 8 {
		s.change(func(k *keptSettings) { k.ID = hex.EncodeToString(random(8)) })
	}
	return s
}

func (s *settings) get() keptSettings {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.kept
}

// change writes a new file before it replaces the old one, so that there is always a whole one.
func (s *settings) change(edit func(*keptSettings)) {
	s.mu.Lock()
	defer s.mu.Unlock()
	edit(&s.kept)
	b, err := json.MarshalIndent(s.kept, "", "  ")
	if err == nil {
		os.MkdirAll(filepath.Dir(s.path), 0o700)
		if err = os.WriteFile(s.path+".new", b, 0o600); err == nil {
			err = os.Rename(s.path+".new", s.path)
		}
	}
	if err != nil {
		note("the settings can't be saved: %v", err)
	}
}

func openKey(b []byte) []byte {
	if key, err := unprotect(b); err == nil && len(key) == 32 {
		return key
	}
	return nil
}

func (s *settings) pairingKey() []byte { return openKey(s.get().PairingKey) }

// setPairingKey also forgets the name of the phone from before.
func (s *settings) setPairingKey(key []byte) {
	var kept []byte
	if key != nil {
		var err error
		if kept, err = protect(key); err != nil {
			note("the key can't be protected: %v", err)
			return
		}
	}
	s.change(func(k *keptSettings) { k.PairingKey, k.PhoneName = kept, "" })
}

func (s *settings) phone(of func(*keptSettings) *map[string]keptPhone, id string) []byte {
	s.mu.Lock()
	p, ok := (*of(&s.kept))[id]
	s.mu.Unlock()
	if !ok {
		return nil
	}
	return openKey(p.Key)
}

// keepPhone keeps a key for an id. Without a key it is forgotten.
func (s *settings) keepPhone(of func(*keptSettings) *map[string]keptPhone, id string, key []byte, name string) {
	var kept []byte
	if key != nil {
		var err error
		if kept, err = protect(key); err != nil {
			return
		}
	} else if s.phone(of, id) == nil {
		return
	}
	s.change(func(k *keptSettings) {
		all := of(k)
		if key == nil {
			delete(*all, id)
			return
		}
		if *all == nil {
			*all = map[string]keptPhone{}
		}
		(*all)[id] = keptPhone{kept, name}
	})
}

func senders(k *keptSettings) *map[string]keptPhone   { return &k.Senders }
func receivers(k *keptSettings) *map[string]keptPhone { return &k.Receivers }
