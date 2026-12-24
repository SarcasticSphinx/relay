"use client";

import { useEffect, useRef, useState } from "react";
import { Heading } from "@/components/words";
import { say } from "@/lib/say";
import { COLOR } from "@/lib/things";

export type Step = { title: string; drawing: React.ReactNode; text: React.ReactNode };
const SYSTEMS = { mac: "Mac", windows: "Windows" } as const;
type System = keyof typeof SYSTEMS;

/** The steps for one kind of computer. The ring at the top of the page counts along. */
export function Setup({ steps }: { steps: Record<System, Step[]> }) {
  const [system, setSystem] = useState<System>("mac"), list = useRef<HTMLOListElement>(null), at = useRef(-1);
  useEffect(() => { if (/Windows/.test(navigator.userAgent)) setSystem("windows"); }, []);
  useEffect(() => {
    const eye = new IntersectionObserver((seen) => {
      for (const e of seen) {
        const i = [...list.current!.children].indexOf(e.target), n = steps[system].length;
        if (!e.isIntersecting || i === at.current) continue;
        at.current = i;
        say({ id: `step-${i}`, color: COLOR.lilac, part: (i + 1) / n, left: { text: `Step ${i + 1}` }, right: { text: `of ${n}` } }, 1800);
      }
    }, { rootMargin: "-45% 0px -45% 0px" });
    [...list.current!.children].forEach((c) => eye.observe(c));
    return () => eye.disconnect();
  }, [system, steps]);

  return (
    <div className="mx-auto max-w-7xl px-5 pt-12 md:px-8 md:pt-16">
      <fieldset className="relative grid w-full max-w-sm grid-cols-2 rounded-full bg-raised p-1.5">
        <legend className="sr-only">Your computer</legend>
        <span aria-hidden="true" className={`absolute inset-y-1.5 left-1.5 w-[calc(50%-0.375rem)] rounded-full bg-relay transition-transform duration-500 ease-spring ${system === "windows" ? "translate-x-full" : ""}`} />
        {(Object.keys(SYSTEMS) as System[]).map((s) => (
          <label key={s} className={`relative cursor-pointer rounded-full py-2.5 text-center text-lg font-medium transition-colors has-focus-visible:outline-3 has-focus-visible:outline-link ${system === s ? "text-white" : ""}`}>
            <input type="radio" name="system" checked={system === s} onChange={() => setSystem(s)} className="absolute size-0 opacity-0" />{SYSTEMS[s]}
          </label>
        ))}
      </fieldset>
      <ol ref={list} className="mt-14 grid gap-20 md:gap-28">
        {steps[system].map((s, i) => (
          <li key={`${system}-${s.title}`} className="grid items-center gap-x-16 gap-y-7 md:grid-cols-2">
            <div>{s.drawing}</div>
            <div className="max-w-lg">
              <Heading className="text-3xl font-semibold tracking-tight md:text-4xl">{`${i + 1}. ${s.title}`}</Heading>
              <div className="prose mt-4 text-lg">{s.text}</div>
            </div>
          </li>
        ))}
      </ol>
    </div>
  );
}
