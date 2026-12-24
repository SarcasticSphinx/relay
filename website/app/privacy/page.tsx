import type { Metadata } from "next";
import { Title } from "@/components/title";
import { page } from "@/lib/content";

export const metadata: Metadata = { title: "Privacy", description: "What Relay handles, why, and where it goes. No server, no accounts, no ads, no analytics." };

export default function Page() {
  return (
    <>
      <Title about="Relay has no server, no accounts, no ads and no analytics. Here is everything it handles, and where that goes.">Your things stay yours.</Title>
      <div className="mx-auto max-w-7xl px-5 pt-14 md:px-8 md:pt-20"><div className="prose" dangerouslySetInnerHTML={{ __html: page("PRIVACY.md") }} /></div>
    </>
  );
}
