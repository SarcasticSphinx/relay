"use client";

import { Menu, X } from "lucide-react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { HungryVoid, type Thing } from "@/components/hungry-void";
import { Logo } from "@/components/logo";
import { Pointer } from "@/components/pointer";
import { listen } from "@/lib/say";
import { PAGES } from "@/lib/site";
import { said } from "@/lib/things";

/** The page's own camera. Its ring shows how far you have read, and says when something was copied or is on its way. */
function PageVoid() {
  const [thing, setThing] = useState<Thing | null>(null), [read, setRead] = useState(false), [away, setAway] = useState(false);
  const far = useRef(0), timer = useRef(0), path = usePathname();

  useEffect(() => {
    const scroll = () => {
      far.current = scrollY / Math.max(1, document.documentElement.scrollHeight - innerHeight);
      setRead(scrollY > 40);
      // The home page has a big one, and two at once would be one too many.
      const big = document.querySelector("[data-big-void]")?.getBoundingClientRect();
      setAway(!!big && big.top < innerHeight * 0.45 && big.bottom > innerHeight * 0.3);
    };
    scroll();
    addEventListener("scroll", scroll, { passive: true });
    addEventListener("resize", scroll);
    return () => {
      removeEventListener("scroll", scroll);
      removeEventListener("resize", scroll);
    };
  }, [path]);

  useEffect(() => {
    listen((t, ms) => {
      setThing(t);
      clearTimeout(timer.current);
      timer.current = window.setTimeout(() => setThing(null), ms);
    });
    const copy = () => {
      setThing(said("copied", "Copied"));
      clearTimeout(timer.current);
      timer.current = window.setTimeout(() => setThing(null), 1800);
    };
    addEventListener("copy", copy);
    return () => {
      listen(null);
      removeEventListener("copy", copy);
    };
  }, []);

  const reading: Thing = { id: "reading", color: "#749bff", part: () => far.current };
  return (
    <div className={`pointer-events-none absolute left-1/2 top-2.5 -translate-x-1/2 transition-[scale,opacity] duration-300 ${away ? "scale-0 opacity-0" : ""}`}>
      <HungryVoid thing={thing ?? (read ? reading : null)} className="h-11 w-52" />
    </div>
  );
}

export function Header() {
  const [open, setOpen] = useState(false), path = usePathname().replace(/\/$/, "");
  useEffect(() => setOpen(false), [path]);
  const main = PAGES.slice(0, 3);
  return (
    <header className="fixed inset-x-0 top-0 z-50">
      <div className="absolute inset-x-0 top-0 -z-10 h-20 bg-linear-to-b from-paper from-70% to-transparent" />
      <PageVoid />
      <Pointer />
      <div className="mx-auto flex h-16 max-w-7xl items-center justify-between px-5 md:px-8">
        <Link href="/" className="flex items-center gap-2.5 text-lg font-semibold tracking-tight" aria-label="Relay, home">
          <Logo className="size-8" /><span className="max-sm:hidden">Relay</span>
        </Link>
        <nav className="flex items-center gap-7 max-md:hidden" aria-label="Main">
          {main.slice(1).map((p) => (
            <Link key={p.href} href={p.href} aria-current={path === p.href ? "page" : undefined} className="under py-2 font-medium text-soft transition-colors hover:text-ink aria-[current]:text-ink">{p.name}</Link>
          ))}
          <Link href="/download" className="btn btn-ink px-5 py-2.5 font-medium">Download</Link>
        </nav>
        <button type="button" onClick={() => setOpen(!open)} aria-expanded={open} aria-label={open ? "Close menu" : "Open menu"} className="-mr-2 grid size-11 place-items-center rounded-full md:hidden">
          {open ? <X /> : <Menu />}
        </button>
      </div>
      {open && (
        <nav className="fixed inset-0 -z-20 flex flex-col justify-center gap-5 bg-paper px-8 md:hidden" aria-label="Menu">
          {PAGES.map((p, i) => (
            <Link key={p.href} href={p.href} onClick={() => setOpen(false)} className="rise text-4xl font-semibold tracking-tight" style={{ "--i": i } as React.CSSProperties}>{p.name}</Link>
          ))}
        </nav>
      )}
    </header>
  );
}
