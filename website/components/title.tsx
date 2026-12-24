import { Words } from "@/components/words";

/** The top of every page but the first. */
export function Title({ children, about }: { children: string; about?: React.ReactNode }) {
  return (
    <header className="mx-auto grid max-w-7xl gap-6 px-5 pt-32 md:grid-cols-[1.45fr_1fr] md:gap-12 md:px-8 md:pt-40">
      <h1 className="big"><Words>{children}</Words></h1>
      {about && <p className="body rise max-w-md md:pt-3" style={{ "--i": 1.5 } as React.CSSProperties}>{about}</p>}
    </header>
  );
}
