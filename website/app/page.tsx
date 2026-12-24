import { BigVoid } from "@/components/big-void";
import { Devices } from "@/components/devices";
import { Film } from "@/components/film";
import { Halves } from "@/components/halves";
import { Lens } from "@/components/lens";
import { Row } from "@/components/row";
import { Heading, Statement } from "@/components/words";

const ALSO = [
  ["No shared Wi-Fi", "Your phone and your computer can connect directly, so a train or a café is no problem."],
  ["People nearby", "Send files to friends who have Relay. You both compare a code, and nothing arrives until they accept."],
  ["Screenshots", "Take one on the computer, and it’s ready to paste on the phone. You turn this on yourself."],
  ["It reconnects", "Come back to your desk and the two find each other. There’s nothing to open."],
];

export default function Home() {
  return (
    <>
      <Devices />
      <section className="mx-auto max-w-7xl px-5 pb-16 pt-24 md:px-8 md:pb-28 md:pt-40">
        <Statement>Your phone and your laptop sit next to each other all day and act like strangers. Relay introduces them. No ads, no middleman, no cable.</Statement>
      </section>
      <section aria-label="The film" className="mx-auto max-w-7xl px-5 pb-24 md:px-8 md:pb-40">
        <Film />
      </section>
      <BigVoid />
      <section className="mx-auto max-w-7xl px-5 pt-32 md:px-8 md:pt-44">
        <div className="flex flex-wrap items-end justify-between gap-x-12 gap-y-5">
          <Heading className="mid max-w-xl">Only your two devices can read it.</Heading>
          <p className="body max-w-md">Everything is encrypted with keys that never leave them. Move over the sentence to see what anyone in between would get.</p>
        </div>
        <Lens />
        <p className="body max-w-2xl"><strong className="font-semibold text-ink">There’s no middleman.</strong> What you send goes from one device to the other, and nowhere else.</p>
      </section>
      <section className="mx-auto max-w-7xl px-5 pt-32 md:px-8 md:pt-44">
        <Heading>And it keeps out of your way.</Heading>
        <dl className="mt-10 grid gap-x-16 md:grid-cols-2">
          {ALSO.map(([name, text]) => (
            <Row key={name} className="py-7"><dt className="text-xl font-semibold tracking-tight">{name}</dt><dd className="body mt-2 max-w-md">{text}</dd></Row>
          ))}
        </dl>
      </section>
      <section id="get" className="mx-auto max-w-7xl px-5 pt-32 md:px-8 md:pt-44">
        <Heading className="mid mb-10">It takes two. Get both.</Heading>
        <Halves />
      </section>
    </>
  );
}
