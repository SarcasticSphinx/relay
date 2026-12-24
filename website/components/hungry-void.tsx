"use client";

import { Pause, Phone, Zap, type LucideIcon } from "lucide-react";
import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { arc, BODY, HOLE, LOUD, outline, PLACE, RING, Side, SIGN, tune, waves } from "@/lib/shape";

export type Beside = { text?: string | (() => string); icon?: LucideIcon; button?: LucideIcon; lines?: boolean };
export type Thing = {
  id: string;
  color: string;
  /** How much of the ring is in its colour, from 0 to 1. */
  part?: number | (() => number);
  left?: Beside;
  right?: Beside;
  /** The ring moves with the music. */
  loud?: boolean;
  /** The ring is in this many pieces. */
  pieces?: number;
  thick?: boolean;
};

const TRACK = "#3a3a3f";
/** Solid in the app, too. */
const SOLID: LucideIcon[] = [Pause, Phone, Zap];
const same = (a?: Beside, b?: Beside) =>
  a === b || (!!a && !!b && a.icon === b.icon && a.button === b.button && a.lines === b.lines && (a.text === b.text || (typeof a.text === "function" && typeof b.text === "function")));
const words = (b?: Beside) => (typeof b?.text === "function" ? b.text() : (b?.text ?? ""));

/** The ring around a phone's camera, with the app's own shape and movements. `thing` is what it shows; without one, only the camera is there. */
export function HungryVoid({ thing, wide = 200, className }: { thing: Thing | null; wide?: number; className?: string }) {
  const svg = useRef<SVGSVGElement>(null), black = useRef<SVGPathElement>(null), whole = useRef<SVGGElement>(null);
  const rings = [useRef<SVGGElement>(null), useRef<SVGGElement>(null)], cut = useRef<SVGPathElement>(null);
  const boxes = [useRef<SVGGElement>(null), useRef<SVGGElement>(null)], texts = [useRef<SVGTextElement>(null), useRef<SVGTextElement>(null)];
  const [beside, setBeside] = useState<[Beside | undefined, Beside | undefined]>([undefined, undefined]);
  const clip = useId();

  const now = useRef({
    thing: null as Thing | null, old: null as Thing | null, change: 1, there: 0, body: BODY, time: 0,
    sides: [new Side(), new Side()], beside: [undefined, undefined] as [Beside | undefined, Beside | undefined],
    seen: false, frame: 0, last: 0, calm: false,
  }).current;

  /** Draws one thing's ring into a group of two paths: the track, and the part in its colour. */
  const ring = (g: SVGGElement | null, t: Thing | null, time: number) => {
    if (!g) return;
    const [track, line] = g.children as unknown as SVGPathElement[];
    if (!t) return g.setAttribute("display", "none");
    g.removeAttribute("display");
    const part = Math.max(0, Math.min(1, typeof t.part === "function" ? t.part() : (t.part ?? 1)));
    track.setAttribute("stroke", part < 1 || t.pieces ? TRACK : "none");
    line.setAttribute("stroke", part > 0.002 ? t.color : "none");
    line.setAttribute("stroke-width", t.thick ? "4" : "2.7");
    if (t.loud) {
      const notes = now.calm ? [0.2, 0.2, 0.1, 0, 0] : tune(time);
      track.setAttribute("d", waves(notes, part, 1, time));
      line.setAttribute("d", waves(notes, 0, part, time));
    } else if (t.pieces) {
      const n = t.pieces, gap = 0.035;
      let all = "", done = "";
      for (let i = 0; i < n; i++) {
        const from = i / n + gap / 2 + 0.018, long = 1 / n - gap - 0.036, p = Math.max(0, Math.min(1, part * n - i));
        all += arc(long, RING, from);
        if (p > 0) done += arc(long * p, RING, from);
      }
      track.setAttribute("d", all);
      line.setAttribute("d", done || "M0 0");
    } else {
      track.setAttribute("d", arc(1));
      line.setAttribute("d", arc(part));
    }
  };

  const draw = (dt: number) => {
    now.time += dt;
    const goal = now.thing ? 1 : 0;
    now.there += (goal - now.there) * Math.min(1, dt * (goal ? 14 : 9));
    if (Math.abs(goal - now.there) < 0.004) now.there = goal;
    now.change = Math.min(1, now.change + dt / 0.5);
    now.body += ((now.thing?.loud ? LOUD : BODY) - now.body) * Math.min(1, dt * 10);
    const want = [now.thing?.left, now.thing?.right] as const;
    let swap = false;
    now.sides.forEach((s, i) => {
      const other = !same(now.beside[i], want[i]);
      s.step(other || !now.thing ? 0 : s.to, dt);
      // What was there goes first; only then does the new one come.
      if (other && s.seen() === 0 && s.out < 14) {
        now.beside = now.beside.map((b, n) => (n === i ? want[i] : b)) as typeof now.beside;
        s.to = 0;
        swap = true;
      }
      const g = boxes[i].current, t = texts[i].current;
      if (g) g.style.opacity = String(s.seen());
      if (t && typeof now.beside[i]?.text === "function") {
        const say = words(now.beside[i]);
        if (t.textContent !== say) {
          const longer = t.textContent?.length !== say.length;
          t.textContent = say;
          if (longer) s.fit(t.getComputedTextLength(), !!now.beside[i]!.button, !!now.beside[i]!.icon);
        }
      }
      if (g?.dataset.lines) {
        const notes = now.calm ? [0.3, 0.3, 0.2, 0.2, 0.1] : tune(now.time), order = [4, 2, 1, 0, 1, 3, 4];
        [...g.querySelectorAll("line")].forEach((l, n) => {
          const high = (3 + 14 * Math.min(1, notes[order[n]] * (n % 2 ? 1 : 0.86))) / 2, was = Number(l.dataset.high ?? 1.5), h = was + (high - was) * Math.min(1, dt * 16);
          l.dataset.high = String(h);
          l.setAttribute("y1", String(-h));
          l.setAttribute("y2", String(h));
        });
      }
    });
    if (swap) setBeside(now.beside);

    const small = HOLE / now.body;
    whole.current?.setAttribute("transform", `scale(${small + (1 - small) * now.there})`);
    black.current?.setAttribute("d", outline(now.sides[0], now.sides[1], now.body));
    ring(rings[0].current, now.change < 1 ? now.old : null, now.time);
    ring(rings[1].current, now.thing ?? now.old, now.time);
    // The new one goes once around the camera, over the one before.
    const e = now.change < 0.5 ? 2 * now.change ** 2 : 1 - 2 * (1 - now.change) ** 2;
    cut.current?.setAttribute("d", e >= 1 || !now.thing ? "M-60-60H60V60H-60Z" : `M0 0L0-40${arc(e, 40).replace(/^M[^A]*/, "")}Z`);
    return now.there !== goal || now.change < 1 || now.sides.some((s) => s.speed !== 0) || !!now.thing?.loud || typeof now.thing?.part === "function" ||
      [0, 1].some((i) => typeof now.beside[i]?.text === "function" || (now.thing && !same(now.beside[i], want[i])));
  };

  const run = () => {
    if (now.frame || !now.seen) return;
    now.last = performance.now();
    const step = (t: number) => {
      const dt = now.calm ? 0.5 : Math.min(0.034, Math.max(0.001, (t - now.last) / 1000));
      now.last = t;
      now.frame = draw(dt) && now.seen ? requestAnimationFrame(step) : 0;
    };
    now.frame = requestAnimationFrame(step);
  };

  useEffect(() => {
    if (thing?.id !== now.thing?.id) {
      now.old = now.thing ?? now.old;
      now.change = now.thing && thing ? 0 : 1;
    }
    if (thing || now.thing) now.thing = thing;
    run();
  });

  useLayoutEffect(() => {
    beside.forEach((b, i) => {
      if (b) now.sides[i].fit(b.text ? (texts[i].current?.getComputedTextLength() ?? 0) : 0, !!b.button || !!b.lines, !!b.icon);
    });
    run();
  }, [beside]);

  useEffect(() => {
    now.calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
    draw(0.001);
    const eye = new IntersectionObserver(([e]) => {
      now.seen = e.isIntersecting;
      run();
    });
    eye.observe(svg.current!);
    return () => {
      eye.disconnect();
      cancelAnimationFrame(now.frame);
      now.frame = 0;
    };
  }, []);

  return (
    <svg ref={svg} viewBox={`${-wide / 2} -21 ${wide} 42`} className={`pointer-events-none ${className ?? ""}`} overflow="visible" aria-hidden="true">
      <defs><clipPath id={clip}><path ref={cut} d="M-60-60H60V60H-60Z" /></clipPath></defs>
      <g ref={whole}>
        <path ref={black} className="fill-black" />
        {[0, 1].map((i) => {
          const b = beside[i], way = i ? 1 : -1, Icon = b?.icon, Button = b?.button, at = b?.text ? now.sides[i].to || PLACE : PLACE;
          return (
            <g key={i} ref={boxes[i]} style={{ opacity: 0 }} data-lines={b?.lines ? "yes" : undefined}>
              {b?.text && (
                <text ref={texts[i]} x={25 * way} dy=".355em" textAnchor={i ? "start" : "end"} className="fill-white text-[13px] font-medium tabular-nums">{words(b)}</text>
              )}
              {Icon && <Icon x={SIGN * way - 8} y={-8} width={16} height={16} strokeWidth={2.2} color={thing?.color ?? now.old?.color} fill={SOLID.includes(Icon) ? "currentColor" : "none"} />}
              {Button && (
                <g transform={`translate(${at * way} 0)`}>
                  <circle r="13" fill={thing?.color ?? now.old?.color} />
                  <Button x={-7} y={-7} width={14} height={14} strokeWidth={2.2} color="#000" fill={SOLID.includes(Button) ? "#000" : "none"} />
                </g>
              )}
              {b?.lines && [0, 1, 2, 3, 4, 5, 6].map((n) => (
                <line key={n} x1={PLACE + (n - 3) * 3.2} x2={PLACE + (n - 3) * 3.2} y1="-1.5" y2="1.5" stroke={thing?.color ?? now.old?.color} strokeWidth="1.8" strokeLinecap="round" />
              ))}
            </g>
          );
        })}
        {rings.map((r, i) => (
          <g key={i} ref={r} fill="none" strokeLinecap="round" strokeLinejoin="round" clipPath={i ? `url(#${clip})` : undefined}>
            <path strokeWidth="2.4" /><path strokeWidth="2.7" />
          </g>
        ))}
      </g>
      <circle r={HOLE} className="fill-black" />
      <circle r="4.6" fill="#0d0f16" /><circle r="2.4" fill="#151a2b" /><circle cx="-1.5" cy="-1.6" r=".8" fill="#4a5680" />
    </svg>
  );
}
