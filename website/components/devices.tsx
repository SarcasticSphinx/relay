"use client";

import { BatteryCharging, Bell, BellOff, Check, Copy, Image as Picture } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";
import { HungryVoid, type Thing } from "@/components/hungry-void";
import { TRAIL } from "@/components/logo";
import { Words } from "@/components/words";
import { code, copiedLink, copiedNumber, file } from "@/lib/things";

type Place = "laptop" | "phone";
const STEPS = 5, GAP = 838;

/** The picture both devices look onto. Only together do they show all of Relay's logo. Its three discs are layers of their own, so they can drift. */
function Wall({ x, y }: { x: number; y: number }) {
  return (
    <div className="wall absolute h-530 w-1200" style={{ left: `calc(var(--spacing) * ${-x})`, top: `calc(var(--spacing) * ${-y})` }} aria-hidden="true">
      {[TRAIL[0], TRAIL[1], null].map((d, i) => (
        <svg key={i} viewBox="0 0 1200 530" data-far={6 + i * 7} className="far absolute inset-0 size-full max-w-none overflow-visible">
          {d ? <path transform="translate(240 -254) scale(10)" d={d} fill={i ? "#bccfff" : "#749bff"} /> : <circle cx="860" cy="230" r="165" fill="#fff" />}
        </svg>
      ))}
    </div>
  );
}

function Photo() {
  return (
    <svg viewBox="0 0 138 92" className="block w-full round-9" aria-hidden="true">
      <rect width="138" height="92" fill="#f3c9a5" /><circle cx="96" cy="38" r="13" fill="#fff3df" />
      <path d="M0 58 28 36l22 17 26-26 34 32 28-14v47H0z" fill="#b9705a" /><path d="M0 74 34 55l30 15 32-19 42 22v19H0z" fill="#6d3b46" />
    </svg>
  );
}

const Panel = ({ on, className = "", children }: { on: boolean; className?: string; children: React.ReactNode }) => (
  <div className={`swap absolute ${className}`} data-on={on}>{children}</div>
);

const Action = ({ icon: Icon, children, ...rest }: { icon: typeof Bell } & React.ButtonHTMLAttributes<HTMLButtonElement>) => (
  <button type="button" {...rest} className="mt-4 btn btn-blue inline-flex items-center gap-2.5 px-6 py-3 font-medium">
    <Icon className="go size-5" />{children}
  </button>
);

export function Devices() {
  const box = useRef<HTMLElement>(null), set = useRef<HTMLDivElement>(null), photo = useRef<HTMLDivElement>(null);
  const [step, setStep] = useState(0), [thing, setThing] = useState<Thing | null>(null);
  const [place, setPlace] = useState<Place>("laptop"), [held, setHeld] = useState(false), [dropped, setDropped] = useState(false), [moving, setMoving] = useState(false);
  const [note, setNote] = useState("Dinner at 8. Call 555 0142"), [pasted, setPasted] = useState(""), [copies, setCopies] = useState(0);
  const [ringing, setRinging] = useState(false), [digits, setDigits] = useState("482913"), [typed, setTyped] = useState(0), [codes, setCodes] = useState(0);
  const timers = useRef<number[]>([]), began = useRef(0), touched = useRef(false), at = useRef<Place>("laptop");

  const later = useCallback((f: () => void, ms: number) => void timers.current.push(window.setTimeout(f, ms)), []);
  const stop = useCallback(() => {
    timers.current.forEach(clearTimeout);
    timers.current = [];
    setThing(null);
    setMoving(false);
    setRinging(false);
  }, []);

  const send = useCallback((to: Place) => {
    if (at.current === to) return;
    stop();
    at.current = to;
    setPlace(to);
    setMoving(true);
    began.current = performance.now() + 250;
    later(() => setThing(file(() => Math.max(0, Math.min(1, (performance.now() - began.current) / 1300)), false)), 60);
    later(() => { setThing(file(() => 1, true)); setMoving(false); }, 1750);
    later(() => setThing(null), 3900);
  }, [later, stop]);

  const copy = useCallback((text: string) => {
    if (!text.trim()) return;
    stop();
    setCopies((n) => n + 1);
    later(() => {
      setPasted(text.trim());
      setThing(/https?:\/\/|www\.|\b[\w-]+\.(com|org|net|dev|io)\b/i.test(text) ? copiedLink : /(\+?\d[\d ()-]{5,}\d)/.test(text) ? copiedNumber : null);
    }, 650);
    later(() => setThing(null), 8000);
  }, [later, stop]);

  const arrive = useCallback((fresh: boolean) => {
    stop();
    const next = fresh ? String(100000 + Math.floor(Math.random() * 900000)) : "482913";
    setDigits(next);
    setTyped(0);
    setCodes((n) => n + 1);
    later(() => setThing(code(next)), 350);
    for (let i = 1; i <= 6; i++) later(() => setTyped(i), 1900 + i * 70);
    later(() => setThing(null), 9000);
  }, [later, stop]);

  const ring = useCallback((on: boolean) => {
    stop();
    setRinging(on);
    if (on) later(() => setRinging(false), 9000);
  }, [later, stop]);

  // Which part is on show depends only on how far the page has moved.
  useEffect(() => {
    const scroll = () => {
      if (!box.current) return;
      const r = box.current.getBoundingClientRect(), far = Math.max(0, Math.min(1, -r.top / (r.height - innerHeight)));
      setStep(Math.round(far * (STEPS - 1)));
      if (r.bottom > 0) { drift.page = far; catchUp(); }
    };
    scroll();
    addEventListener("scroll", scroll, { passive: true });
    addEventListener("resize", scroll);
    return () => {
      removeEventListener("scroll", scroll);
      removeEventListener("resize", scroll);
    };
  }, []);

  // Each part shows once by itself what it is about.
  useEffect(() => {
    stop();
    const start = [() => send("phone"), () => { if (at.current === "phone") send("laptop"); }, () => copy(note), () => ring(true), () => arrive(false)][step];
    const wait = window.setTimeout(() => { if (step > 1 || !touched.current) start(); }, step ? 900 : 2100);
    return () => clearTimeout(wait);
    // Only when another part comes, not while somebody is typing.
  }, [step]);
  useEffect(() => () => timers.current.forEach(clearTimeout), []);

  // The discs drift with the pointer and with the page, and always catch up softly.
  const drift = useRef({ x: 0, y: 0, page: 0, now: [0, 0, 0], frame: 0, last: 0 }).current;
  const catchUp = useCallback(() => {
    if (drift.frame || matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const discs = [...set.current!.querySelectorAll<SVGElement>("[data-far]")];
    drift.last = performance.now();
    drift.frame = requestAnimationFrame(function step(t) {
      const goal = [drift.x, drift.y, drift.page], part = 1 - Math.exp(-Math.min(50, t - drift.last) / 170);
      drift.last = t;
      drift.now = drift.now.map((v, i) => v + (goal[i] - v) * part);
      const [x, y, page] = drift.now;
      for (const d of discs) {
        const far = Number(d.dataset.far);
        d.style.transform = `translate3d(${(x * far).toFixed(2)}px, ${((y - page * 2.6) * far).toFixed(2)}px, 0)`;
      }
      drift.frame = goal.some((g, i) => Math.abs(g - drift.now[i]) > 0.002) ? requestAnimationFrame(step) : 0;
    });
  }, [drift]);
  useEffect(() => () => cancelAnimationFrame(drift.frame), [drift]);

  const look = (e: React.PointerEvent) => {
    if (e.pointerType !== "mouse") return;
    drift.x = (e.clientX / innerWidth) * 2 - 1;
    drift.y = (e.clientY / innerHeight) * 2 - 1;
    catchUp();
  };

  const grab = (e: React.PointerEvent<HTMLDivElement>) => {
    const el = photo.current!, unit = set.current!.offsetWidth / 1200, x = e.clientX, y = e.clientY;
    touched.current = true;
    stop();
    setDropped(false);
    el.setPointerCapture(e.pointerId);
    setHeld(true);
    const move = (m: PointerEvent) => { el.style.translate = `${m.clientX - x}px ${m.clientY - y}px`; };
    const drop = (d: PointerEvent) => {
      el.removeEventListener("pointermove", move);
      el.removeEventListener("pointerup", drop);
      el.removeEventListener("pointercancel", drop);
      setHeld(false);
      const over: Place = (d.clientX - set.current!.getBoundingClientRect().left) / unit > GAP ? "phone" : "laptop";
      // Both at once, so that it flies on from here instead of jumping back first.
      el.dataset.held = "false";
      el.style.translate = "";
      setDropped(true);
      if (d.type === "pointerup") send(over);
      later(() => setDropped(false), 950);
    };
    el.addEventListener("pointermove", move);
    el.addEventListener("pointerup", drop);
    el.addEventListener("pointercancel", drop);
  };

  /** Somebody who tabs into a part that isn't on show gets it. */
  const go = (i: number) => {
    const r = box.current!, way = r.offsetHeight - innerHeight;
    if (i !== step) scrollTo({ top: r.offsetTop + (way * i) / (STEPS - 1), behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth" });
  };

  const files = step < 2, says = [
    <>
      <h1 className="big"><Words>{"Phone & laptop,\nfused."}</Words></h1>
      <div className="rise max-w-md" style={{ "--i": 5 } as React.CSSProperties}>
        <p className="body">Relay makes your Android phone and your Mac or PC work like one device. What you start on one is ready on the other.</p>
        <div className="mt-4 flex flex-wrap items-center gap-x-6 gap-y-3">
          <Link href="/download" className="btn btn-blue px-7 py-3.5 text-lg font-medium">Get Relay</Link>
          <Link href="/setup" className="link font-medium">See the setup</Link>
        </div>
      </div>
    </>,
    <>
      <h2 className="big"><Words>Files just go.</Words></h2>
      <div className="max-w-md">
        <p className="body">Drag the photo across. It travels straight from one device to the other, and carries on by itself if the connection drops.</p>
        <Action icon={Picture} onClick={() => { touched.current = true; send(place === "laptop" ? "phone" : "laptop"); }}>{place === "laptop" ? "Send to the phone" : "Send to the laptop"}</Action>
      </div>
    </>,
    <>
      <h2 className="big"><Words>One clipboard.</Words></h2>
      <div className="max-w-md">
        <p className="body">Write something on the laptop and copy it. Your phone has it, and offers to call the number or open the link.</p>
        <Action icon={Copy} onClick={() => copy(note)}>Copy the note</Action>
      </div>
    </>,
    <>
      <h2 className="big"><Words>Lost it? Ring it.</Words></h2>
      <div className="max-w-md">
        <p className="body">Your laptop makes your phone ring, even when it’s on silent. Its battery level is there, too.</p>
        <Action icon={ringing ? BellOff : Bell} onClick={() => ring(!ringing)}>{ringing ? "Stop ringing" : "Ring the phone"}</Action>
      </div>
    </>,
    <>
      <h2 className="big"><Words>Codes come to you.</Words></h2>
      <div className="max-w-md">
        <p className="body">A login code reaches the phone, and you paste it on the laptop. Only the code is sent, never the message. It’s off until you turn it on.</p>
        <Action icon={Check} onClick={() => arrive(true)}>Get another code</Action>
      </div>
    </>,
  ];

  return (
    <section ref={box} className="relative h-[460svh]" onPointerMove={look} aria-label="What Relay does">
      <div className="pin sticky top-0 flex h-svh flex-col overflow-clip pt-20 full:pt-24 short:grid short:grid-cols-[1fr_1.25fr] short:gap-4 short:pt-18">
        <div className="mx-auto grid w-full max-w-7xl flex-none px-5 md:px-8 short:pr-0">
          {says.map((s, i) => (
            <div key={i} data-on={step === i} data-past={i < step || undefined} onFocus={() => go(i)} className="turn col-start-1 row-start-1 grid content-start gap-3 sm:gap-5 full:grid-cols-[1.45fr_1fr] full:gap-12 full:pt-3 [&>div]:full:pt-2">{s}</div>
          ))}
        </div>

        <div className="stage mx-auto my-3 flex min-h-0 w-full max-w-[74rem] flex-1 items-center full:mb-[3.5svh] full:mt-6 short:overflow-clip short:[mask-image:linear-gradient(to_right,#0000,#000_2.5rem)]">
          <div ref={set} className="set relative select-none text-white" data-step={step}>
            {ringing && [0, 1, 2].map((i) => (
              <span key={i} className="absolute left-788 top-33 size-460 animate-[ripple_1.8s_linear_infinite] rounded-full border-2 border-relay" style={{ animationDelay: `${i * 0.6}s` }} />
            ))}

            <div className="laptop absolute inset-0">
              <div className="absolute left-60 top-30 h-474 w-720 bg-black round-24">
                <div className="absolute inset-12 overflow-hidden bg-relay round-13">
                  <Wall x={72} y={42} />
                  <div className="absolute inset-x-0 top-0 flex h-24 items-center justify-end gap-12 bg-[#1448d6] px-14 type-12 font-medium">
                    <svg viewBox="42 28 40 48" className="h-14 w-14" aria-hidden="true"><path d={TRAIL[0]} fill="#fff" opacity=".6" /><path d={TRAIL[1]} fill="#fff" opacity=".8" /><circle cx="62" cy="48.4" r="16.5" fill="#fff" /></svg>
                    <span>9:41</span>
                  </div>

                  <Panel on={step === 2} className="left-440 top-70 w-242 full:left-60 full:w-450">
                    <div className="bg-[#171a22] p-16 round-16">
                      <label htmlFor="note" className="type-13 font-medium text-[#a0a8ba]">Note</label>
                      <textarea id="note" value={note} maxLength={90} spellCheck={false} onFocus={() => { touched.current = true; }} onChange={(e) => setNote(e.target.value)}
                        className="mt-8 block h-130 w-full resize-none select-text bg-transparent type-22 leading-[1.3] outline-none full:h-100 full:type-26" />
                      <button type="button" onClick={() => copy(note)} className="mt-10 btn btn-white flex h-40 items-center gap-8 px-18 type-15 font-medium"><Copy className="size-17" />Copy</button>
                    </div>
                  </Panel>

                  <Panel on={step === 3} className="right-12 top-34 w-238">
                    <div className="bg-[#2a2c33] p-16 round-16">
                      <div className="flex items-center justify-between">
                        <div><p className="type-17 font-semibold">Pixel 8a</p><p className="type-13 text-[#b4b9c6]">Connected, 94%</p></div>
                        <button type="button" onClick={() => ring(!ringing)} aria-label={ringing ? "Stop ringing" : "Ring the phone"} className={`grid size-46 place-items-center rounded-full ${ringing ? "bg-white text-black" : "bg-[#43464f]"}`}><Bell className="size-20" /></button>
                      </div>
                      <div className="mt-14 grid h-36 place-items-center bg-[#0a7aff] type-14 font-medium round-18">Send Files…</div>
                    </div>
                  </Panel>

                  <Panel on={step === 4} className="left-436 top-74 w-248 full:left-190 full:w-316">
                    <div className="bg-[#171a22] px-16 py-22 text-center round-16">
                      <p className="type-18 font-semibold">Enter your code</p>
                      <div className="mt-16 flex justify-center gap-5">
                        {[...digits].map((d, i) => (
                          <span key={i} className={`grid h-44 w-32 place-items-center border-2 type-20 font-semibold tabular-nums round-9 ${i < typed ? "border-relay" : "border-[#3a3f4d]"}`}>
                            {i < typed && <span className="animate-[pop_0.35s_var(--ease-out)]">{d}</span>}
                          </span>
                        ))}
                      </div>
                      <p className={`mt-14 type-13 ${typed === 6 ? "text-[#81c995]" : "text-[#a0a8ba]"}`}>{typed === 6 ? "Pasted" : "Waiting for the code"}</p>
                    </div>
                  </Panel>
                </div>
              </div>
              <div className="absolute left-14 top-500 h-15 w-812 bg-[#a9b1c4] round-8 dark:bg-[#4b5264]" />
              <div className="absolute left-14 top-500 h-4 w-812 bg-[#cbd2e2] round-3 dark:bg-[#6a7288]" />
            </div>

            <div className="phone absolute inset-0">
              <div className={`absolute left-900 top-20 h-495 w-236 bg-black round-46 ${ringing ? "animate-[shake_0.9s_linear_infinite]" : ""}`}>
                <div className="absolute inset-9 overflow-hidden bg-relay round-38">
                  <Wall x={909} y={29} />
                  <div className="absolute inset-x-0 top-0 h-70 bg-linear-to-b from-[#0b2a86] to-transparent" />
                  <div className="swap absolute inset-0 bg-[#0b0d12]" data-on={ringing}>
                    <p className="absolute inset-x-0 top-150 text-center type-26 font-semibold">Ringing</p>
                    <button type="button" onClick={() => ring(false)} aria-label="Stop ringing" className="absolute bottom-60 left-73 grid size-72 place-items-center rounded-full bg-white text-black"><BellOff className="size-28" /></button>
                  </div>
                  <span className="absolute left-17 top-15 type-12 font-semibold">9:41</span>
                  <BatteryCharging className="absolute right-15 top-14 size-17" />

                  <Panel on={step === 2} className="inset-x-10 top-150">
                    <div className="bg-[#171a22] p-14 round-20">
                      <p className="type-12 text-[#a0a8ba]">{pasted ? "On your phone" : "Nothing copied yet"}</p>
                      <p key={pasted} className="mt-6 min-h-60 animate-[pop_0.5s_var(--ease-out)] type-17 leading-[1.3] wrap-anywhere">{pasted}</p>
                    </div>
                  </Panel>

                  <Panel on={step === 4} className="inset-x-10 top-66">
                    <div key={codes} className="rise bg-[#171a22] p-13 round-20">
                      <p className="type-12 text-[#a0a8ba]">WhatsApp</p>
                      <p className="mt-3 type-14 leading-[1.35]">{digits} is your login code. Don’t share it.</p>
                    </div>
                  </Panel>

                  <HungryVoid thing={thing} className="absolute left-29 top-5 h-34 w-160" />
                </div>
              </div>
            </div>

            {step === 2 && copies > 0 && (
              <span key={copies} aria-hidden="true" className="pointer-events-none absolute left-0 top-0 grid size-52 animate-[cross_0.8s_cubic-bezier(0.5,0,0.3,1)_forwards] place-items-center rounded-full bg-black opacity-0"><Copy className="size-24" /></span>
            )}

            <div ref={photo} onPointerDown={files ? grab : undefined} data-on={files} data-held={held} data-dropped={dropped}
              className={`swap photo absolute left-0 top-0 touch-none [--home:625] full:[--home:330] ${held ? "z-10 cursor-grabbing" : "cursor-grab"}`}>
              <div
                style={{ transform: `translate(calc(var(--spacing) * ${place === "laptop" ? "var(--home)" : 1018}), calc(var(--spacing) * ${place === "laptop" ? 230 : 250})) translate(-50%, -50%)` }}>
                <div className={`w-160 bg-[#0d1017] p-8 shadow-[0_calc(var(--spacing)*10)_calc(var(--spacing)*30)_#0009] transition-[scale,opacity] duration-300 round-16 ${held ? "scale-108" : ""} ${moving ? "opacity-60" : ""}`}>
                  <Photo />
                  <p className="px-3 pt-6 pb-1 type-14 font-medium">Holiday.jpg</p>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}
