import Link from "next/link";
import { Title } from "@/components/title";

export default function NotFound() {
  return (
    <>
      <Title about={<>There’s no page at this address. It may have moved, or the link is wrong. <Link href="/" className="link">Go to the first page</Link></>}>Swallowed by the void.</Title>
      <div className="h-[30svh]" />
    </>
  );
}
