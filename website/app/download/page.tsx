import type { Metadata } from "next";
import Link from "next/link";
import { Halves } from "@/components/halves";
import { Row } from "@/components/row";
import { Title } from "@/components/title";
import { Heading } from "@/components/words";
import { DOWNLOADS, GUIDE, REPO, SUMS } from "@/lib/site";

export const metadata: Metadata = { title: "Download", description: "Relay is a pair of apps: one for your Android phone, and one for your Mac or Windows PC." };

const NOTES = [
  ["Your computer will warn you once", <>Relay isn’t registered with Apple or Microsoft yet, so both stop it the first time. <Link href="/setup" className="link">The setup</Link> shows which button to click.</>],
  ["The phone needs a cable, for now", <>Until Relay is on Google Play, Android may refuse the file if you open it on the phone. Installing it with a cable works, and you only do it once.</>],
  ["Made and tested on a Pixel 8a", <>Copying from the phone relies on Android’s own “copied” pop-up, which some brands change. Everything else should work on any phone with Android 14 or later.</>],
  ["Check your download", <>Each version comes with <a className="link" href={SUMS}>checksums</a>. <Link href="/security" className="link">Security</Link> says how to use them. The code is <a className="link" href={REPO}>on GitHub</a> for everybody to read.</>],
] as const;

export default function Page() {
  return (
    <>
      <Title about="Relay is a pair of apps. Get the one for your phone and the one for your computer.">Get both halves.</Title>
      <div className="mx-auto max-w-7xl px-5 pt-12 md:px-8 md:pt-16"><Halves level="h2" /></div>
      <section className="mx-auto max-w-7xl px-5 pt-28 md:px-8">
        <Heading>What you need</Heading>
        <dl className="mt-8">
          {Object.values(DOWNLOADS).map((d) => (
            <div key={d.name} className="grid gap-x-12 border-t border-line py-5 text-lg md:grid-cols-[1fr_2.6fr]"><dt className="font-semibold">{d.name}</dt><dd className="text-soft">{d.needs}, with Bluetooth</dd></div>
          ))}
        </dl>
      </section>
      <section className="mx-auto max-w-7xl px-5 pt-28 md:px-8">
        <Heading>Good to know</Heading>
        <dl className="mt-8 grid gap-x-16 md:grid-cols-2">
          {NOTES.map(([name, text]) => (
            <Row key={name} className="py-7"><dt className="text-xl font-semibold tracking-tight">{name}</dt><dd className="body mt-2 max-w-md">{text}</dd></Row>
          ))}
        </dl>
        <p className="body mt-4">Prefer paper? <a href={GUIDE} className="link">The whole setup as a PDF</a></p>
      </section>
    </>
  );
}
