import { drawings, type Shape } from "@/lib/content";

const all = drawings();
const COLORS: Record<string, string> = {
  frame: "#000", screen: "var(--drawn-screen)", bar: "var(--drawn-bar)", soft: "var(--drawn-soft)", ink: "var(--ink)", primary: "#1f5eff", onprimary: "#fff",
  brand: "#1f5eff", trailend: "#749bff", trail: "#bccfff", white: "#fff", mark: "#e8710a",
};
const color = (name: string) => COLORS[name] ?? "var(--soft)";

function Parts({ shapes }: { shapes: Shape[] }) {
  return shapes.map(({ kind, at, words }, i) => {
    const [a, b, c, d, e, f, g] = at;
    if (kind === "rect") return <rect key={i} x={a} y={b} width={c} height={d} rx={e} fill={color(f)} />;
    if (kind === "ring") return <rect key={i} x={a} y={b} width={c} height={d} rx={e} fill="none" strokeWidth={f} stroke={color(g)} />;
    if (kind === "dot") return <circle key={i} cx={a} cy={b} r={c} fill={color(d)} />;
    if (kind === "line") return <polyline key={i} points={at.slice(2).join(" ")} fill="none" strokeWidth={a} stroke={color(b)} strokeLinecap="round" strokeLinejoin="round" pathLength={1} className={b === "primary" ? "drawn" : undefined} />;
    if (kind === "text" || kind === "left") return <text key={i} x={a} y={b} dy=".35em" fontSize={c} fontWeight="600" fill={color(d)} textAnchor={kind === "text" ? "middle" : "start"}>{words}</text>;
    if (kind === "use") return <g key={i} transform={`translate(${b} ${c}) scale(${d})`}><Parts shapes={all[`def ${a}`]} /></g>;
    return null;
  });
}

export function Drawing({ name }: { name: string }) {
  return (
    <svg viewBox="0 0 320 180" className="block w-full overflow-hidden rounded-[2rem] bg-[var(--drawn)]" aria-hidden="true">
      <Parts shapes={all[`scene ${name}`]} />
    </svg>
  );
}
