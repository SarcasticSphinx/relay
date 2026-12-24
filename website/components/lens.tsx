"use client";

import { useEffect, useRef, useState } from "react";

const TEXT = "Dinner at eight. The key is under the blue pot.", SIGNS = "x7Kq#9fZ@3mW&8vR%2pL$5tB!4hY?6nD";

/** A sentence, and a round window in which it looks as it does on its way: encrypted. The window follows the pointer. */
export function Lens() {
  const box = useRef<HTMLDivElement>(null), over = useRef<HTMLDivElement>(null), [turn, setTurn] = useState(0);

  useEffect(() => {
    const el = box.current!, calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
    let frame = 0, last = 0, x = 0, y = 0, led = 0, tx = 0, ty = 0;
    const move = (e: PointerEvent) => {
      const r = el.getBoundingClientRect();
      tx = e.clientX - r.left;
      ty = e.clientY - r.top;
      led = performance.now();
    };
    const step = (t: number) => {
      const w = el.offsetWidth, h = el.offsetHeight;
      if (!led || t - led > 2500) {
        // Alone, it wanders along the sentence.
        tx = w * (0.5 + 0.42 * Math.sin(t / 2300));
        ty = h * (0.5 + 0.22 * Math.sin(t / 1500));
      }
      // All of it stays in sight.
      const r = over.current!.offsetWidth < 700 ? 80 : 144;
      x += (Math.max(r, Math.min(w - r, tx)) - x) * 0.09;
      y += (Math.max(r, Math.min(h - r, ty)) - y) * 0.09;
      over.current!.style.clipPath = `circle(var(--r) at ${x.toFixed(1)}px ${y.toFixed(1)}px)`;
      if (t - last > 110) {
        last = t;
        setTurn((n) => n + 1);
      }
      frame = calm ? 0 : requestAnimationFrame(step);
    };
    const eye = new IntersectionObserver(([e]) => {
      cancelAnimationFrame(frame);
      frame = e.isIntersecting ? requestAnimationFrame(step) : 0;
    });
    if (calm) { x = tx = el.offsetWidth / 2; y = ty = el.offsetHeight / 2; }
    eye.observe(el);
    el.addEventListener("pointermove", move);
    return () => {
      eye.disconnect();
      cancelAnimationFrame(frame);
      el.removeEventListener("pointermove", move);
    };
  }, []);

  const size = "text-[clamp(2.4rem,7.6vw,6.5rem)] font-semibold leading-[1.12] tracking-[-0.04em]";
  return (
    <div ref={box} className="relative -mx-4 cursor-none select-none px-4 py-14 [--r:80px] min-[45rem]:[--r:144px]">
      <p className={size}>{TEXT}</p>
      <div ref={over} data-lens aria-hidden="true" className="absolute inset-0 overflow-clip bg-black px-4 py-14 [clip-path:circle(0)]">
        <p className={`${size} text-[#a8b8ff]`}>
          {TEXT.split(" ").map((word, w) => (
            <span key={w}>{w > 0 && " "}
              <span className="inline-block">
                {[...word].map((c, i) => (
                  <span key={i} className="relative inline-block"><span className="invisible">{c}</span>
                    <span className="absolute inset-x-[-1em] text-center text-[0.72em] leading-[1.55]">{SIGNS[(w * 7 + i * 5 + Math.floor((turn + i * 3 + w) / 4) * 11) % SIGNS.length]}</span>
                  </span>
                ))}
              </span>
            </span>
          ))}
        </p>
      </div>
    </div>
  );
}
