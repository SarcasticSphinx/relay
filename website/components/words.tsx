"use client";

import { Fragment, useEffect, useRef } from "react";

const css = (i: number) => ({ "--i": i }) as React.CSSProperties;

/** Sets data-in on an element once it comes into view. */
export function useSeen<T extends Element>(margin = "0px 0px -12% 0px") {
  const ref = useRef<T>(null);
  useEffect(() => {
    const el = ref.current!, eye = new IntersectionObserver(([e]) => {
      if (!e.isIntersecting) return;
      el.setAttribute("data-in", "");
      eye.disconnect();
    }, { rootMargin: margin });
    eye.observe(el);
    return () => eye.disconnect();
  }, [margin]);
  return ref;
}

/** A text whose words rise one after the other. A line break is a "\n". */
export function Words({ children, from = 0 }: { children: string; from?: number }) {
  let n = from;
  return children.split("\n").map((line, l) => (
    <Fragment key={l}>
      {l > 0 && <br />}
      {line.split(" ").map((w, i) => <Fragment key={i}>{i > 0 && " "}<span className="word"><span style={css(n++)}>{w}</span></span></Fragment>)}
    </Fragment>
  ));
}

export function Heading({ children, className = "mid" }: { children: string; className?: string }) {
  return <h2 ref={useSeen<HTMLHeadingElement>()} className={`seen ${className}`}><Words>{children}</Words></h2>;
}

/** One sentence that lights up word by word while it moves up the page. */
export function Statement({ children }: { children: string }) {
  const words = children.split(" ");
  return (
    <p className="statement">
      {words.map((w, i) => <Fragment key={i}>{i > 0 && " "}<span style={{ "--at": (i / words.length).toFixed(3) } as React.CSSProperties}>{w}</span></Fragment>)}
    </p>
  );
}

/** A name whose letters come out of the camera above it. */
export function FromTheVoid({ children }: { children: string }) {
  const middle = (children.length - 1) / 2;
  return (
    <h2 ref={useSeen<HTMLHeadingElement>("0px 0px -25% 0px")} className="big seen">
      <span className="sr-only">{children}</span>
      <span aria-hidden="true">
        {children.split(" ").map((word, w, all) => {
          const before = all.slice(0, w).join(" ").length + (w ? 1 : 0);
          return <Fragment key={w}>{w > 0 && " "}<span className="inline-block whitespace-nowrap">{[...word].map((c, i) => <span key={i} className="letter" style={{ "--i": Math.abs(before + i - middle), "--way": middle - before - i } as React.CSSProperties}>{c}</span>)}</span></Fragment>;
        })}
      </span>
    </h2>
  );
}
