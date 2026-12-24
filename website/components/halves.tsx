"use client";

import { ArrowRight, Check, Download, Laptop, Smartphone } from "lucide-react";
import Link from "next/link";
import { useEffect, useState } from "react";
import { say } from "@/lib/say";
import { DOWNLOADS } from "@/lib/site";
import { file } from "@/lib/things";

type System = keyof typeof DOWNLOADS;

function Get({ system, main }: { system: System; main?: boolean }) {
  const d = DOWNLOADS[system], [got, setGot] = useState(false);
  const start = () => {
    const from = performance.now();
    setGot(true);
    say(file(() => Math.min(1, (performance.now() - from) / 1100), false), 1300);
    setTimeout(() => say(file(() => 1, true), 1800), 1300);
  };
  return (
    <a href={d.url} onClick={start} className={`btn flex items-center justify-between gap-6 px-6 py-4 ${!main ? "btn-dim" : system === "android" ? "btn-white" : "btn-white-on-blue"}`}>
      <span className="text-lg font-medium">{d.name}</span>
      <span className="flex items-center gap-3"><span className="tabular-nums">{d.size}</span>{got ? <Check className="size-5" /> : <Download className="down size-5" />}</span>
    </a>
  );
}

/** Relay is a pair of apps: one for the phone, one for the computer. The two halves come together as they scroll into view. */
export function Halves({ level: H = "h3" }: { level?: "h2" | "h3" }) {
  const [system, setSystem] = useState<System>("mac");
  useEffect(() => {
    const a = navigator.userAgent;
    setSystem(/Android/.test(a) ? "android" : /Windows/.test(a) ? "windows" : "mac");
  }, []);
  const computers: System[] = system === "windows" ? ["windows", "mac"] : ["mac", "windows"];
  return (
    <div className="joins grid gap-2 md:grid-cols-2 md:gap-0">
      <div className="flex min-h-96 flex-col justify-between gap-12 rounded-[2.5rem] bg-black p-8 text-white md:rounded-r-none md:p-12">
        <div><Smartphone className="size-10" /><H className="mt-6 text-3xl font-semibold tracking-tight md:text-4xl">One for your phone</H><p className="mt-3 text-lg text-[#b4bccd]">{DOWNLOADS.android.needs}, with Bluetooth. Coming to Google Play.</p></div>
        <Get system="android" main />
      </div>
      <div className="flex min-h-96 flex-col justify-between gap-12 rounded-[2.5rem] bg-relay p-8 text-white md:rounded-l-none md:p-12">
        <div><Laptop className="size-10" /><H className="mt-6 text-3xl font-semibold tracking-tight md:text-4xl">One for your computer</H><p className="mt-3 text-lg text-white">macOS 14 or later, or Windows 10 and 11, with Bluetooth.</p></div>
        <div className="grid gap-3">{computers.map((c, i) => <Get key={c} system={c} main={i === 0} />)}</div>
      </div>
      <p className="pt-6 text-lg text-soft md:col-span-2"><Link href="/setup" className="link inline-flex items-center gap-1.5 font-medium">Set both up in a few minutes <ArrowRight className="size-4" /></Link></p>
    </div>
  );
}
