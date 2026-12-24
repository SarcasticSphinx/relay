import Link from "next/link";
import { Logo } from "@/components/logo";
import { PAGES, REPO } from "@/lib/site";

export function Footer() {
  return (
    <footer className="mt-32 border-t border-line">
      <div className="mx-auto flex max-w-7xl flex-wrap items-start justify-between gap-x-16 gap-y-10 px-5 py-14 md:px-8">
        <div className="max-w-xs">
          <Logo className="size-10" />
          <p className="mt-4 text-soft">Phone &amp; laptop, fused. No ads, no middleman.</p>
        </div>
        <nav className="grid grid-cols-2 gap-x-14 gap-y-3 font-medium sm:grid-cols-3" aria-label="All pages">
          {PAGES.map((p) => <Link key={p.href} href={p.href} className="under w-fit py-1 text-soft hover:text-ink">{p.name}</Link>)}
          <a href={REPO} className="under w-fit py-1 text-soft hover:text-ink">GitHub</a>
        </nav>
        <p className="w-full text-sm text-soft">Relay is not connected with Apple, Google, Microsoft, Spotify, WhatsApp, Uber, Pathao, foodpanda or Foodi.</p>
      </div>
    </footer>
  );
}
