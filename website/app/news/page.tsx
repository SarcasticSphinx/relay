import type { Metadata } from "next";
import { Title } from "@/components/title";
import { versions } from "@/lib/content";
import { REPO } from "@/lib/site";

export const metadata: Metadata = { title: "What’s new", description: "What changed in each version of Relay." };

const day = (date: string) => new Date(`${date}T12:00:00Z`).toLocaleDateString("en-GB", { day: "numeric", month: "long", year: "numeric", timeZone: "UTC" });

export default function Page() {
  return (
    <>
      <Title about={<>All apps share one version number. Update both sides for everything new. Every version is on <a className="link" href={`${REPO}/releases`}>GitHub</a>.</>}>What’s new</Title>
      <div className="mx-auto max-w-7xl px-5 pt-14 md:px-8 md:pt-20">
        {versions().map((v) => (
          <article key={v.name} className="grid gap-x-12 gap-y-2 border-t border-line py-10 md:grid-cols-[1fr_2.6fr]">
            <div className="md:sticky md:top-28 md:self-start"><h2 className="text-4xl font-semibold tracking-tight">{v.name}</h2><p className="mt-1 text-soft">{day(v.date)}</p></div>
            <div className="prose [&>:first-child]:mt-1" dangerouslySetInnerHTML={{ __html: v.html }} />
          </article>
        ))}
      </div>
    </>
  );
}
