import type { Metadata } from "next";
import { Title } from "@/components/title";
import { page } from "@/lib/content";

export const metadata: Metadata = { title: "Security", description: "How Relay protects what you send, how to check a download, and how to report a problem." };

export default function Page() {
  return (
    <>
      <Title about="How Relay protects what you send, how to check a download, and how to report a problem.">Built so nobody has to be trusted.</Title>
      <div className="mx-auto max-w-7xl px-5 pt-14 md:px-8 md:pt-20"><div className="prose" dangerouslySetInnerHTML={{ __html: page("SECURITY.md") }} /></div>
    </>
  );
}
