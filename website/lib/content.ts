import { readFileSync } from "node:fs";
import { join } from "node:path";
import { marked } from "marked";
import { REPO } from "@/lib/site";

const base = process.env.SITE_BASE || "";
const read = (file: string) => readFileSync(join(process.cwd(), "..", file), "utf8");
/** Files of the repository that have a page here; the others are linked on GitHub. */
const OWN: Record<string, string> = { "PRIVACY.md": "/privacy/", "SECURITY.md": "/security/", "CHANGELOG.md": "/news/" };

const html = (text: string) =>
  (marked.parse(text, { async: false }) as string)
    .replace(/href="([A-Z]+\.md)(#[^"]*)?"/g, (_, file, part = "") => (OWN[file] ? `href="${base}${OWN[file]}${part}"` : `href="${REPO}/blob/main/${file}${part}"`))
    .replace(/<table>[^]*?<\/table>/g, (table) => {
      // On a phone every row stands alone, and its cells say themselves what they are.
      const names = [...table.matchAll(/<th[^>]*>(.*?)<\/th>/g)].map((m) => m[1].replace(/<[^>]+>/g, ""));
      return table.replace(/<tr>[^]*?<\/tr>/g, (row) => { let i = 0; return row.replace(/<td/g, () => `<td data-name="${names[i++] ?? ""}"`); });
    });

/** A text of the repository without its title, so that the website and GitHub always say the same. */
export const page = (file: string) => html(read(file).replace(/^# .*\n/, ""));

export type Version = { name: string; date: string; html: string };
export const versions = (): Version[] =>
  read("CHANGELOG.md").split(/^## /m).slice(1).map((v) => {
    const [head, ...rest] = v.split("\n"), [, name, date] = head.match(/^(\S+) \((.*)\)/) ?? [, head, ""];
    return { name: name!, date: date!, html: html(rest.join("\n")) };
  });

/** The drawings that all of Relay's apps share, see guide/scenes.txt. */
export type Shape = { kind: string; at: string[]; words: string };
export function drawings() {
  const all: Record<string, Shape[]> = {};
  let now: Shape[] = [];
  for (const line of read("guide/scenes.txt").split("\n")) {
    if (!line.trim() || line.startsWith("#")) continue;
    const w = line.split(" ");
    if (w[0] === "def" || w[0] === "scene") now = all[`${w[0]} ${w[1]}`] = [];
    else now.push({ kind: w[0], at: w.slice(1), words: w.slice(5).join(" ") });
  }
  return all;
}
