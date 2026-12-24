import { Bike, Check, Copy, CornerUpRight, FileDown, Flashlight, Link, Pause, Phone, Timer, Zap, type LucideIcon } from "lucide-react";
import type { Thing } from "@/components/hungry-void";

/** The app's own colours. */
export const COLOR = { blue: "#8ab4f8", yellow: "#fdd663", green: "#1ed760", cyan: "#78d9ec", light: "#ffe2a8", orange: "#fcad70", mint: "#81c995", white: "#e8eaed", lilac: "#a8b8ff" };

export const said = (id: string, text: string): Thing => ({ id, color: COLOR.white, part: 1, left: { icon: Check }, right: { text } });
export const copiedNumber: Thing = { id: "number", color: COLOR.lilac, part: 0.82, left: { button: Phone } };
export const copiedLink: Thing = { id: "link", color: COLOR.lilac, part: 0.82, left: { button: Link } };
export const code = (digits: string): Thing => ({ id: `code-${digits}`, color: COLOR.blue, left: { text: digits.slice(0, 3) }, right: { text: digits.slice(3), button: Copy } });
export const file = (part: () => number, done: boolean): Thing =>
  done ? { id: "file-done", color: COLOR.white, left: { icon: Check }, right: { text: "Saved" } }
    : { id: "file", color: COLOR.white, part, left: { text: () => `${Math.round(part() * 100)}%` }, right: { icon: FileDown } };

export type Show = { icon: LucideIcon; solid?: boolean; name: string; about: string; thing: Thing };

/** What Hungry Void shows on the home page. `began` is when the one on show came. */
export const shows = (began: () => number): Show[] => {
  const since = () => (performance.now() - began()) / 1000, left = () => Math.max(0, 272 - since());
  return [
    { icon: Timer, name: "Your timer", about: "Exact to the second, without opening the clock.",
      thing: { id: "timer", color: COLOR.yellow, part: () => left() / 300, left: { icon: Timer }, right: { text: () => `${Math.floor(Math.ceil(left()) / 60)}:${String(Math.ceil(left()) % 60).padStart(2, "0")}` } } },
    { icon: Pause, solid: true, name: "Your music", about: "The ring moves with what Spotify plays. Tap to pause, hold for the card.",
      thing: { id: "music", color: COLOR.green, part: () => 0.42 + since() / 200, loud: true, left: { button: Pause }, right: { lines: true } } },
    { icon: CornerUpRight, name: "Your next turn", about: "From Google Maps, and it stays until you get there.",
      thing: { id: "route", color: COLOR.cyan, part: 0.38, left: { text: "250 m" }, right: { icon: CornerUpRight } } },
    { icon: Bike, name: "Your dinner", about: "Deliveries and rides from Uber, Pathao, foodpanda and Foodi.",
      thing: { id: "ride", color: COLOR.orange, part: 0.7, pieces: 4, left: { text: "12 min" }, right: { icon: Bike } } },
    { icon: Copy, name: "Your login code", about: "One tap copies it. After 30 seconds it’s gone.",
      thing: { ...code("482913"), id: "code", part: () => Math.max(0, 1 - since() / 30) } },
    { icon: Phone, solid: true, name: "What you copied", about: "Copy a number, link or address, and call it, open it or go there.", thing: copiedNumber },
    { icon: Zap, solid: true, name: "Your battery", about: "How full it is, the moment you plug in.",
      thing: { id: "power", color: COLOR.mint, part: 0.73, left: { icon: Zap }, right: { text: "73%" } } },
    { icon: Flashlight, name: "Your flashlight", about: "So you never leave it on again. Hold to set how bright it is.",
      thing: { id: "torch", color: COLOR.light, thick: true, left: { text: "100%" }, right: { icon: Flashlight } } },
  ];
};
