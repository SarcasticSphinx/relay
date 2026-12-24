"use client";

import { useSeen } from "@/components/words";

/** A part of a list, whose line draws itself. */
export function Row({ children, className = "" }: { children: React.ReactNode; className?: string }) {
  return <div ref={useSeen<HTMLDivElement>()} className={`row ${className}`}>{children}</div>;
}
