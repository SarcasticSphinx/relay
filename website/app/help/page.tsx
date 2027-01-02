import type { Metadata } from "next";
import Link from "next/link";
import { Questions, type Question } from "@/components/questions";
import { Title } from "@/components/title";
import { Heading } from "@/components/words";
import { REPO } from "@/lib/site";

export const metadata: Metadata = { title: "Help", description: "Answers about pairing, files, the clipboard, Hungry Void and privacy in Relay." };

const groups: { name: string; all: Question[] }[] = [
  { name: "Start", all: [
    { ask: "Do I need both apps?", find: "phone computer mac windows iphone", answer: <p>Yes. Relay is a pair: one app on an Android phone, one on a Mac or a Windows PC. There’s no app for the iPhone.</p> },
    { ask: "The two don’t find each other", find: "pair pairing bluetooth connect connection code", answer: <><p>Turn on Bluetooth on both, and keep them close. Leave Relay open on the phone, and the pairing window open on the computer.</p><p>A phone is paired with one computer at a time. If it was paired with another one, choose <strong>Pair another</strong> in Relay on the phone.</p></> },
    { ask: "Android says the setting is restricted", find: "accessibility access permission", answer: <p>Go to Settings &gt; Apps &gt; Relay, tap <strong>⋮</strong> and choose <strong>Allow restricted settings</strong>. Then turn Relay on under Accessibility again.</p> },
    { ask: "My computer says Relay can’t be trusted", find: "warning blocked open anyway publisher run gatekeeper smartscreen", answer: <p>Relay isn’t registered with Apple or Microsoft, so both warn the first time. <Link href="/setup">The setup</Link> shows what to click, and <Link href="/security">Security</Link> how to check that your download is the real one.</p> },
  ] },
  { name: "Files", all: [
    { ask: "How do I send a file?", find: "share send drop photo", answer: <><p><strong>From the phone:</strong> choose Share, then Relay, then your computer.</p><p><strong>From a Mac:</strong> drop files on Relay’s icon in the menu bar, or choose Share, then Relay.</p><p><strong>From a PC:</strong> drop files on Relay’s window, or right-click them and choose Send with Relay.</p><p>They arrive in Downloads. If the phone is locked, the file waits until you unlock it.</p></> },
    { ask: "Does it need Wi-Fi?", find: "wifi wi-fi network internet offline hotspot direct", answer: <p>Not a shared one. Files go over a Wi-Fi both are on, or straight from one to the other. For that, Wi-Fi has to be turned on, and the phone asks for its permission the first time. Everything else goes over Bluetooth. Relay never needs the internet.</p> },
    { ask: "How big can a file be?", find: "size limit large gb", answer: <p>Relay has no limit of its own. It only keeps 200 MiB of storage free on the device that receives it.</p> },
    { ask: "Can I send to somebody else?", find: "friend people nearby other share", answer: <p>Yes, to anybody nearby who has Relay open. You both compare a code, and the other person accepts. Between a PC and a phone that isn’t yours, both need the same Wi-Fi.</p> },
  ] },
  { name: "Clipboard and codes", all: [
    { ask: "Copying from my phone doesn’t work", find: "copy paste clipboard samsung brand", answer: <p>Relay notices a copy by Android’s own “copied” pop-up, which some brands change or leave out. It’s made and tested on a Pixel. Copying from the computer to the phone doesn’t depend on it.</p> },
    { ask: "Does it copy my passwords, too?", find: "password private security manager", answer: <p>Relay leaves out what an app marks as private, but not every app does that for passwords. You can turn off copying in either direction under <strong>Clipboard</strong>.</p> },
    { ask: "Which login codes does it know?", find: "sms whatsapp text message otp", answer: <p>Codes in WhatsApp messages, once you turn that on under <strong>Login codes</strong>. The version from GitHub can also find them in text messages. Only the code goes to your computer, never the message.</p> },
  ] },
  { name: "Hungry Void", all: [
    { ask: "What can it show?", find: "ring camera timer spotify maps uber music", answer: <p>Timers of Google’s Clock on Android 17, Spotify, Google Maps, deliveries and rides from Uber, Pathao, foodpanda and Foodi, files, login codes, the flashlight, charging, earbuds, and numbers, links and addresses you copied. You choose which ones.</p> },
    { ask: "The ring isn’t exactly around my camera", find: "align position corner", answer: <p>Relay finds the camera by itself on phones from 2020 on. If yours says something wrong, you can align the ring by hand in Relay under <strong>Hungry Void</strong>.</p> },
    { ask: "Why does it ask for the microphone?", find: "microphone listen record permission sound", answer: <p>For two things, both up to you. <strong>Keyless</strong> types what you say, and listens only from your tap on its ring until you stop. What you say stays on the phone. And the ring around the camera can move with the music: Android asks for the same permission before an app may see the sound that is playing, without using the microphone.</p> },
    { ask: "How do I move between things?", find: "swipe tap hold gesture card", answer: <p>Swipe right along the top bar for the next one. Past the last, it hides them all, and a swipe to the left brings them back. A tap opens what’s showing, and holding the camera shows a card.</p> },
  ] },
  { name: "Privacy and battery", all: [
    { ask: "Who can see what I send?", find: "encrypt encrypted server cloud private", answer: <p>Only your two devices. Everything is encrypted with keys that only they have, and there’s no server in between. <Link href="/privacy">Privacy</Link> lists everything Relay handles.</p> },
    { ask: "Does it drain the battery?", find: "power memory energy", answer: <p>On a Pixel 8a, Relay took about 0.3% of the battery’s use and 30 MB of memory.</p> },
    { ask: "How do I remove it?", find: "uninstall delete remove", answer: <p>Uninstall it like any other app. On Android that also deletes its settings and keys. Files you received stay in Downloads.</p> },
  ] },
];

export default function Page() {
  return (
    <>
      <Title about="Short answers to what people run into. Something missing? Ask, and it will be here for the next person.">How can we help?</Title>
      <Questions groups={groups} />
      <section className="mx-auto mt-28 max-w-7xl px-5 md:px-8">
        <div className="flex flex-wrap items-center justify-between gap-8 rounded-[2.5rem] bg-black p-8 text-white md:p-12">
          <div><Heading>Still stuck?</Heading><p className="mt-3 max-w-lg text-lg text-[#b4bccd]">Ask on GitHub. Everybody can read it there, so leave out anything private.</p></div>
          <a href={`${REPO}/issues`} className="btn btn-white px-7 py-3.5 text-lg font-medium">Ask a question</a>
        </div>
      </section>
    </>
  );
}
