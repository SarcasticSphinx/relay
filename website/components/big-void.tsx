"use client";

import { BatteryFull, Wifi } from "lucide-react";
import { useEffect, useMemo, useRef, useState } from "react";
import { HungryVoid } from "@/components/hungry-void";
import { FromTheVoid } from "@/components/words";
import { shows } from "@/lib/things";

/** The top of a phone as wide as the page, where people can try what the ring shows. */
export function BigVoid() {
  const [at, setAt] = useState(0), [open, setOpen] = useState(false), [mine, setMine] = useState(false);
  const began = useRef(0), box = useRef<HTMLElement>(null), from = useRef<number | null>(null);
  const all = useMemo(() => shows(() => began.current), []);
  const pick = (i: number) => {
    began.current = performance.now();
    setAt((i + all.length) % all.length);
  };

  useEffect(() => {
    const eye = new IntersectionObserver(([e]) => {
      if (e.isIntersecting) began.current = performance.now();
      setOpen(e.isIntersecting);
    }, { threshold: 0.45 });
    eye.observe(box.current!);
    return () => eye.disconnect();
  }, []);
  // It moves on by itself until somebody chooses, and never for people who want little motion.
  useEffect(() => {
    if (!open || mine || matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const next = window.setTimeout(() => pick(at + 1), 4800);
    return () => clearTimeout(next);
  }, [open, mine, at]);

  return (
    <section ref={box} data-big-void onFocus={() => setMine(true)} className="px-3 pt-24 md:px-8" aria-label="Hungry Void">
      <div className="grows relative mx-auto max-w-7xl touch-pan-y overflow-hidden rounded-t-[3rem] border-[10px] border-b-0 border-black bg-relay text-white md:rounded-t-[5.5rem] md:border-[14px] md:border-b-0"
        onPointerDown={(e) => { from.current = e.clientX; }}
        onPointerUp={(e) => {
          const way = e.clientX - (from.current ?? e.clientX);
          from.current = null;
          if (Math.abs(way) > 50) { setMine(true); pick(at + (way > 0 ? 1 : -1)); }
        }}>
        <div className="absolute inset-x-0 top-0 h-56 bg-linear-to-b from-[#0b2a86] to-transparent" />
        <div className="relative flex items-center justify-between px-8 pt-8 text-lg font-semibold max-md:hidden md:px-14 md:pt-[4.6rem] md:text-2xl">
          <span>9:41</span><span className="flex gap-3"><Wifi className="size-7" /><BatteryFull className="size-7" /></span>
        </div>
        <HungryVoid thing={open ? all[at].thing : null} className="relative mx-auto mt-6 block w-[min(47rem,112%)] max-md:-ml-[6%] md:-mt-[5.6rem]" />

        <div className="relative px-6 pb-10 pt-10 text-center md:pb-16 md:pt-14">
          <FromTheVoid>Hungry Void</FromTheVoid>
          <p className="mx-auto mt-5 max-w-xl text-lg leading-normal text-white md:text-xl">The camera on your phone was just a hole. Now it opens when there’s something to see, and closes when there isn’t.</p>
          <div className="mt-10 grid" aria-live={mine ? "polite" : "off"}>
            {all.map((s, i) => (
              <div key={s.name} className="swap col-start-1 row-start-1" data-on={i === at}>
                <h3 className="text-2xl font-semibold tracking-tight md:text-3xl">{s.name}</h3>
                <p className="mx-auto mt-2 max-w-md text-lg text-white">{s.about}</p>
              </div>
            ))}
          </div>
          <div className="mx-auto mt-9 grid w-fit grid-cols-4 gap-3.5 sm:grid-cols-8">
            {all.map((s, i) => (
              <button key={s.name} type="button" aria-label={s.name} aria-pressed={i === at} onClick={() => { setMine(true); pick(i); }}
                className="halo relative grid size-15 place-items-center rounded-full transition-colors duration-300 focus-visible:outline-white"
                style={i === at ? { background: s.thing.color, color: "#000" } : { background: "#000", color: s.thing.color }}>
                <svg viewBox="0 0 60 60" className="absolute inset-0 -rotate-90" aria-hidden="true"><circle cx="30" cy="30" r="25.5" fill="none" stroke={i === at ? "#000" : s.thing.color} strokeWidth="2.5" strokeLinecap="round" pathLength="1" /></svg>
                <s.icon className="size-6" fill={s.solid ? "currentColor" : "none"} />
              </button>
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}
