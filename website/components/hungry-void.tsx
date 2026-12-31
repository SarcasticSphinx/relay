"use client";

import { Pause, Phone, Zap, type LucideIcon } from "lucide-react";
import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { arc, BODY, HOLE, LOUD, outline, PLACE, Side, SIGN, Soft, tune, waves } from "@/lib/shape";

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
const colour = (hex: string) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
const words = (b?: Beside) => (typeof b?.text === "function" ? b.text() : (b?.text ?? ""));

/** The ring around a phone's camera, with the app's own shape and movements. `thing` is what it shows; without one, only the camera is there. */
export function HungryVoid({ thing, wide = 200, className }: { thing: Thing | null; wide?: number; className?: string }) {
  const svg = useRef<SVGSVGElement>(null), black = useRef<SVGPathElement>(null), inside = useRef<SVGPathElement>(null), whole = useRef<SVGGElement>(null);
  const track = useRef<SVGPathElement>(null), line = useRef<SVGPathElement>(null);
  const boxes = [useRef<SVGGElement>(null), useRef<SVGGElement>(null)], texts = [useRef<SVGTextElement>(null), useRef<SVGTextElement>(null)];
  const [beside, setBeside] = useState<[Beside | undefined, Beside | undefined]>([undefined, undefined]);
  const clip = useId();
  const [tint, setTint] = useState<[string, string]>(["#ffffff", "#ffffff"]);

  const now = useRef({
    thing: null as Thing | null, old: null as Thing | null, there: 0, time: 0,
    // What the ring looks like at this moment. All of it flows into what comes next, also when that changes again on the way.
    part: new Soft(), loud: new Soft(), thick: new Soft(), split: new Soft(), pieces: 1, color: [new Soft(), new Soft(), new Soft()],
    sides: [new Side(), new Side()], beside: [undefined, undefined] as [Beside | undefined, Beside | undefined],
    tint: ["#ffffff", "#ffffff"] as [string, string], seen: false, frame: 0, last: 0, calm: false,
  }).current;

  /** Moves the ring towards what `t` wants, and draws it. Returns whether it is still on its way. */
  const ring = (t: Thing | null, dt: number, jump: boolean) => {
    if (!t || !track.current || !line.current) return false;
    const goals: [Soft, number][] = [
      [now.part, Math.max(0, Math.min(1, typeof t.part === "function" ? t.part() : (t.part ?? 1)))],
      [now.loud, t.loud ? 1 : 0], [now.thick, t.thick ? 4 : 2.7], [now.split, t.pieces ? 1 : 0],
      ...colour(t.color).map((c, i): [Soft, number] => [now.color[i], c]),
    ];
    if (t.pieces) now.pieces = t.pieces;
    let moving = false;
    for (const [soft, goal] of goals) moving = soft.step(goal, dt, jump) || moving;

    const part = Math.max(0, Math.min(1, now.part.at)), loud = now.loud.at, split = now.split.at;
    const notes = loud > 0.002 ? (now.calm ? [0.2, 0.2, 0.1, 0, 0] : tune(now.time)).map((v) => v * loud) : null;
    const piece = (from: number, to: number) => (notes ? waves(notes, from, to, now.time) : arc(to - from, undefined, from));
    let all = "", done = "";
    if (split > 0.002) {
      for (let i = 0, n = now.pieces; i < n; i++) {
        const from = i / n + 0.0355 * split, long = 1 / n - 0.071 * split, p = Math.max(0, Math.min(1, part * n - i));
        all += piece(from, from + long);
        if (p > 0) done += piece(from, from + long * p);
      }
    } else {
      all = piece(0, 1);
      done = piece(0, part);
    }
    track.current.setAttribute("d", all);
    track.current.setAttribute("stroke", part < 0.999 || split > 0.002 ? TRACK : "none");
    line.current.setAttribute("d", done || "M0 0");
    line.current.setAttribute("stroke", part > 0.002 ? `rgb(${now.color.map((c) => c.at.toFixed(1)).join(" ")})` : "none");
    line.current.setAttribute("stroke-width", now.thick.at.toFixed(3));
    return moving;
  };

  const draw = (dt: number) => {
    now.time += dt;
    const goal = now.thing ? 1 : 0;
    // Coming out of the camera, it already has its shape and colour.
    const jump = now.calm || now.there < 0.02;
    now.there += (goal - now.there) * Math.min(1, dt * (goal ? 14 : 9));
    if (Math.abs(goal - now.there) < 0.004) now.there = goal;
    const moving = ring(now.thing ?? now.old, dt, jump), body = BODY + (LOUD - BODY) * now.loud.at;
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
      // Signs and buttons keep their colour until they are gone.
      if (now.thing && now.tint[i] !== now.thing.color && same(now.beside[i], want[i])) {
        now.tint = now.tint.map((c, n) => (n === i ? now.thing!.color : c)) as typeof now.tint;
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
    if (swap) {
      setBeside(now.beside);
      setTint(now.tint);
    }

    const small = HOLE / body;
    whole.current?.setAttribute("transform", `scale(${small + (1 - small) * now.there})`);
    const shape = outline(now.sides[0], now.sides[1], body);
    black.current?.setAttribute("d", shape);
    inside.current?.setAttribute("d", shape);
    return now.there !== goal || moving || now.sides.some((s) => s.speed !== 0) || !!now.thing?.loud || typeof now.thing?.part === "function" ||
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
    if (thing?.id !== now.thing?.id) now.old = now.thing ?? now.old;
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
      {/* Nothing sticks out of the shape while it closes. */}
      <defs><clipPath id={clip}><path ref={inside} /></clipPath></defs>
      <g ref={whole}>
        <path ref={black} className="fill-black" />
        <g clipPath={`url(#${clip})`}>
          {[0, 1].map((i) => {
            const b = beside[i], way = i ? 1 : -1, Icon = b?.icon, Button = b?.button, at = b?.text ? now.sides[i].to || PLACE : PLACE;
            return (
              <g key={i} ref={boxes[i]} style={{ opacity: 0 }} data-lines={b?.lines ? "yes" : undefined}>
                {b?.text && (
                  <text ref={texts[i]} x={25 * way} dy=".355em" textAnchor={i ? "start" : "end"} className="fill-white text-[13px] font-medium tabular-nums">{words(b)}</text>
                )}
                {Icon && <Icon x={SIGN * way - 8} y={-8} width={16} height={16} strokeWidth={2.2} color={tint[i]} fill={SOLID.includes(Icon) ? tint[i] : "none"} />}
                {Button && (
                  <g transform={`translate(${at * way} 0)`}>
                    <circle r="13" fill={tint[i]} />
                    <Button x={-7} y={-7} width={14} height={14} strokeWidth={2.2} color="#000" fill={SOLID.includes(Button) ? "#000" : "none"} />
                  </g>
                )}
                {b?.lines && [0, 1, 2, 3, 4, 5, 6].map((n) => (
                  <line key={n} x1={PLACE + (n - 3) * 3.2} x2={PLACE + (n - 3) * 3.2} y1="-1.5" y2="1.5" stroke={tint[i]} strokeWidth="1.8" strokeLinecap="round" />
                ))}
              </g>
            );
          })}
        </g>
        <g fill="none" strokeLinecap="round" strokeLinejoin="round">
          <path ref={track} strokeWidth="2.4" /><path ref={line} strokeWidth="2.7" />
        </g>
      </g>
      <circle r={HOLE} className="fill-black" />
      <circle r="4.6" fill="#0d0f16" /><circle r="2.4" fill="#151a2b" /><circle cx="-1.5" cy="-1.6" r=".8" fill="#4a5680" />
    </svg>
  );
}
