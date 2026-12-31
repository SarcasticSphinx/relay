import type { Metadata } from "next";
import { Drawing } from "@/components/drawing";
import { Setup, type Step } from "@/components/setup";
import { Title } from "@/components/title";
import { DOWNLOADS } from "@/lib/site";

export const metadata: Metadata = { title: "Set up", description: "Set Relay up on your phone and your computer, step by step." };

const phone: Step[] = [
  { title: "Install it on the phone", drawing: <Drawing name="cable" />, text: (
    <>
      <p>Until Relay is on Google Play, a cable is the way that works:</p>
      <ul>
        <li>In Settings &gt; About phone, tap <strong>Build number</strong> seven times. Then turn on <strong>USB debugging</strong> in System &gt; Developer options.</li>
        <li>Download <a href={DOWNLOADS.android.url}>{DOWNLOADS.android.file}</a> on the computer, connect the phone and allow the connection on the phone.</li>
        <li>Get Google’s <a href="https://developer.android.com/tools/releases/platform-tools">Platform Tools</a> and open a terminal in their folder. Type <code>./adb install</code> (on Windows <code>.\adb install</code>), a space and the path of the file.</li>
        <li>Turn USB debugging off again.</li>
      </ul>
    </>
  ) },
  { title: "Give Relay access", drawing: <Drawing name="access" />, text: <p>Open Relay on the phone. Tap <strong>Allow</strong>, then <strong>Open Accessibility</strong>. Read how Relay uses Accessibility, tap <strong>I agree</strong>, and turn Relay on.</p> },
  { title: "If the setting is restricted", drawing: <Drawing name="restricted" />, text: <p>Some phones block it at first. Go to Settings &gt; Apps &gt; Relay, tap <strong>⋮</strong> and choose <strong>Allow restricted settings</strong>. Then turn Relay on again.</p> },
  { title: "Keep both close", drawing: <Drawing name="near" />, text: <p>Turn on Bluetooth on both. Leave Relay open on the phone, and the pairing window open on the computer.</p> },
  { title: "Compare the codes", drawing: <Drawing name="code" />, text: <p>The same six digits appear on both. Confirm on each one, and you’re done. From now on they find each other by themselves.</p> },
];

const steps = {
  mac: [
    { title: "Install it on the Mac", drawing: <Drawing name="drag" />, text: <p>Open <a href={DOWNLOADS.mac.url}>{DOWNLOADS.mac.file}</a> and drag Relay onto Applications. Then open Relay. Its icon is in the menu bar.</p> },
    { title: "Allow it to open", drawing: <Drawing name="gate" />, text: <p>macOS stops it the first time, because Relay isn’t registered with Apple. Go to System Settings &gt; Privacy &amp; Security, scroll down and click <strong>Open Anyway</strong>.</p> },
    ...phone,
  ],
  windows: [
    { title: "Install it on the PC", drawing: <Drawing name="taskbar" />, text: <p>Open <a href={DOWNLOADS.windows.url}>{DOWNLOADS.windows.file}</a>. Windows warns about an unknown publisher, because Relay isn’t registered with Microsoft. Click <strong>More info</strong>, then <strong>Run anyway</strong>. Relay’s icon is then at the right end of the taskbar.</p> },
    ...phone,
  ],
};

export default function Page() {
  return (
    <>
      <Title about="You do this once. Choose your computer, and keep the phone and a cable at hand.">Set it up, then forget it.</Title>
      <Setup steps={steps} />
    </>
  );
}
