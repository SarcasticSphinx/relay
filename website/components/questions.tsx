"use client";

import { Plus, Search } from "lucide-react";
import { useState } from "react";

export type Question = { ask: string; find: string; answer: React.ReactNode };

export function Questions({ groups }: { groups: { name: string; all: Question[] }[] }) {
  const [look, setLook] = useState(""), words = look.toLowerCase().split(/\s+/).filter(Boolean);
  const found = groups.map((g) => ({ ...g, all: g.all.filter((q) => words.every((w) => `${q.ask} ${q.find}`.toLowerCase().includes(w))) })).filter((g) => g.all.length);
  return (
    <div className="mx-auto max-w-7xl px-5 pt-12 md:px-8 md:pt-16">
      <label className="flex max-w-lg items-center gap-3 rounded-full bg-raised px-6 py-4 focus-within:outline-3 focus-within:outline-link">
        <Search className="size-5 shrink-0 text-soft" /><span className="sr-only">Search the questions</span>
        <input type="search" value={look} onChange={(e) => setLook(e.target.value)} placeholder="Wi-Fi, battery, pairing…" className="w-full bg-transparent text-lg outline-none placeholder:text-soft" />
      </label>
      <div aria-live="polite">
        {!found.length && <p className="body mt-14">Nothing about “{look}” here. Try another word, or ask below.</p>}
        {found.map((g) => (
          <section key={g.name} className="mt-16 grid gap-x-12 gap-y-3 md:grid-cols-[1fr_2.6fr]">
            <h2 className="text-2xl font-semibold tracking-tight md:pt-5">{g.name}</h2>
            <div>
              {g.all.map((q) => (
                <details key={q.ask} name={words.length ? undefined : "help"} className="group border-b border-line">
                  <summary className="flex items-center justify-between gap-6 py-5 text-xl font-medium">{q.ask}<Plus className="size-6 shrink-0 text-link transition-transform duration-500 ease-spring group-open:rotate-45" /></summary>
                  <div className="prose pb-7 text-lg [&>:first-child]:mt-0">{q.answer}</div>
                </details>
              ))}
            </div>
          </section>
        ))}
      </div>
    </div>
  );
}
