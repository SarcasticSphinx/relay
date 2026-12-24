"use client";

import { useEffect } from "react";

/** Tells a button where the pointer came in and where it left, for the disc that fills it. */
export function Pointer() {
  useEffect(() => {
    const at = (e: PointerEvent) => {
      const b = (e.target as Element).closest?.<HTMLElement>(".btn");
      if (!b || b.contains(e.relatedTarget as Node)) return;
      const r = b.getBoundingClientRect();
      b.style.setProperty("--x", `${e.clientX - r.left}px`);
      b.style.setProperty("--y", `${e.clientY - r.top}px`);
    };
    addEventListener("pointerover", at, { passive: true });
    addEventListener("pointerout", at, { passive: true });
    return () => {
      removeEventListener("pointerover", at);
      removeEventListener("pointerout", at);
    };
  }, []);
  return null;
}
