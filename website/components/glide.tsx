"use client";

import Lenis from "lenis";
import { usePathname } from "next/navigation";
import { useEffect, useLayoutEffect, useRef } from "react";

/** The page glides to where the mouse wheel sends it, instead of jumping there. Fingers scroll as they always do. */
export function Glide() {
  const lenis = useRef<Lenis>(null), path = usePathname();
  useEffect(() => {
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const l = (lenis.current = new Lenis({ lerp: 0.11, autoRaf: true, stopInertiaOnNavigate: true }));
    return () => l.destroy();
  }, []);
  // A new page starts at rest, before Next.js brings it to its top.
  useLayoutEffect(() => {
    lenis.current?.stop();
    lenis.current?.start();
  }, [path]);
  return null;
}
