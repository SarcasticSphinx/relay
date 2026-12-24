/** The two shapes that trail the disc, and the disc. */
export const TRAIL = [
  "M32.31 58.91A8.5 8.5 0 0 0 42.05 72.76A15.3 15.3 0 0 1 32.31 58.91z",
  "M42.75 46.98A12.5 12.5 0 1 0 56.78 66.98A19.3 19.3 0 0 1 42.75 46.98z",
];

export function Logo({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 72 72" className={className} aria-hidden="true">
      <rect width="72" height="72" rx="16" fill="#1f5eff" />
      <g transform="translate(-18 -18)"><path fill="#749bff" d={TRAIL[0]} /><path fill="#bccfff" d={TRAIL[1]} /><circle cx="62" cy="48.4" r="16.5" fill="#fff" /></g>
    </svg>
  );
}
