"use client";

import Lenis from "lenis";
import { usePathname } from "next/navigation";
import { useEffect, useRef } from "react";

/** The page glides to where the mouse wheel sends it, instead of jumping there. Fingers scroll as they always do. */
export function Glide() {
  const lenis = useRef<Lenis>(null), path = usePathname();
  useEffect(() => {
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const l = (lenis.current = new Lenis({ lerp: 0.11, autoRaf: true }));
    return () => l.destroy();
  }, []);
  // A new page starts at rest.
  useEffect(() => {
    lenis.current?.stop();
    lenis.current?.start();
  }, [path]);
  return null;
}
