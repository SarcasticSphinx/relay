import type { Thing } from "@/components/hungry-void";

type Listener = (thing: Thing, forMs: number) => void;
let listener: Listener | null = null;
export const listen = (l: Listener | null) => void (listener = l);
/** Shows something in the ring at the top of the page. */
export const say = (thing: Thing, forMs = 2200) => listener?.(thing, forMs);
