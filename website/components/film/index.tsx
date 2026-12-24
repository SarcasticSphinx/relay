"use client";

import { Maximize, Pause, Play, RotateCcw, Volume2, VolumeX } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { SAID } from "./said";
import still from "./still.jpg";

const large = () => new URL("./large.mp4", import.meta.url).href, small = () => new URL("./small.mp4", import.meta.url).href;
/** Where the sound begins to rise. At 0, browsers take the film for a silent one, let it start, and pause it as soon as it can be heard. */
const QUIET = 0.01;
const round = "btn btn-ink grid size-12 shrink-0 place-items-center";

/**
 * The film. It starts by itself once it is in view, with sound, and rests while it is not. Browsers keep a page silent
 * until somebody has clicked, tapped or pressed a key on it: until then the film plays without sound, and the first click turns it on.
 */
export function Film() {
  const video = useRef<HTMLVideoElement>(null), buttons = useRef<HTMLDivElement>(null), stopped = useRef(false), loud = useRef(true), fading = useRef(0);
  const [playing, setPlaying] = useState(false), [ended, setEnded] = useState(false), [sound, setSound] = useState(false), [line, setLine] = useState("");

  const load = () => {
    const v = video.current!;
    if (!v.src) { v.preload = "auto"; v.src = innerWidth < 768 ? small() : large(); }
    return v;
  };
  const fade = (to: number, then?: () => void) => {
    const v = video.current!, from = v.volume, began = performance.now();
    cancelAnimationFrame(fading.current);
    fading.current = requestAnimationFrame(function step(t) {
      const part = Math.max(0, Math.min(1, (t - began) / 450));
      v.volume = from + (to - from) * part;
      if (part < 1) fading.current = requestAnimationFrame(step);
      else then?.();
    });
  };
  /** Silent it goes round; with sound it is played once. */
  const mute = (on: boolean) => {
    const v = video.current!;
    v.muted = v.loop = on;
  };
  const start = async () => {
    const v = load();
    stopped.current = false;
    if (v.paused) {
      mute(!loud.current);
      v.volume = QUIET;
    }
    try {
      await v.play();
    } catch (e) {
      if ((e as Error).name !== "NotAllowedError" || v.muted) return;
      mute(true);
      await v.play().catch(() => {});
    }
    setSound(!v.muted);
    fade(1);
  };

  useEffect(() => {
    const v = video.current!;
    const { saveData } = (navigator as { connection?: { saveData?: boolean } }).connection ?? {};
    // Whoever wants little motion or little data starts it themselves.
    stopped.current = !!saveData || matchMedia("(prefers-reduced-motion: reduce)").matches;
    const near = new IntersectionObserver(([e]) => {
      if (e.isIntersecting && !stopped.current) { load(); near.disconnect(); }
    }, { rootMargin: "600px 0px" });
    const seen = new IntersectionObserver(([e]) => {
      if (e.isIntersecting) { if (!stopped.current) start(); }
      else if (!v.paused) fade(0, () => v.pause());
    }, { threshold: 0.4 });
    const full = () => { v.controls = document.fullscreenElement === v; };
    const touched = (e: Event) => {
      if (!loud.current || !v.muted || v.paused || buttons.current!.contains(e.target as Node) || navigator.userActivation?.isActive === false) return;
      v.volume = QUIET;
      mute(false);
      setSound(true);
      fade(1);
    };
    near.observe(v);
    seen.observe(v);
    document.addEventListener("fullscreenchange", full);
    document.addEventListener("click", touched);
    document.addEventListener("keydown", touched);
    return () => {
      near.disconnect();
      seen.disconnect();
      cancelAnimationFrame(fading.current);
      document.removeEventListener("fullscreenchange", full);
      document.removeEventListener("click", touched);
      document.removeEventListener("keydown", touched);
    };
  }, []);

  const toggle = () => {
    stopped.current = playing;
    if (playing) video.current!.pause();
    else start();
  };
  const hear = () => {
    loud.current = !sound;
    mute(sound);
    setSound(!sound);
    if (!sound) { video.current!.currentTime = 0; start(); }
  };
  const widen = () => {
    const v = video.current! as HTMLVideoElement & { webkitEnterFullscreen?: () => void };
    start();
    if (v.requestFullscreen) v.requestFullscreen().catch(() => {});
    else v.webkitEnterFullscreen?.();
  };

  const Icon = playing ? Pause : ended ? RotateCcw : Play, name = playing ? "Pause the film" : ended ? "Play the film again" : "Play the film";
  return (
    // As large as the picture and its buttons can be seen together.
    <div className="mx-auto max-w-[max(20rem,calc((100svh-12rem)*16/9))]">
      <div className="grows overflow-clip rounded-3xl bg-black md:rounded-[2.5rem]">
        <video ref={video} className="block aspect-video w-full" poster={still.src} width={1920} height={1080} playsInline preload="none"
          aria-label="Relay in 45 seconds" aria-describedby="film-words"
          onPlay={() => { setPlaying(true); setEnded(false); }} onPause={() => setPlaying(false)}
          onEnded={() => { setEnded(true); stopped.current = true; }}
          onVolumeChange={({ currentTarget: v }) => { if (v.controls) { setSound(!v.muted); loud.current = !v.muted; } }}
          onTimeUpdate={({ currentTarget: v }) => setLine(SAID.findLast(([from]) => from <= v.currentTime)?.[1] ?? "")} />
      </div>
      <div ref={buttons} className="mt-5 flex flex-wrap items-center gap-3">
        <button type="button" onClick={hear} className="btn btn-blue flex h-12 items-center gap-2.5 px-6 font-medium">
          {sound ? <VolumeX className="size-5" aria-hidden /> : <Volume2 className="size-5" aria-hidden />}{sound ? "Turn sound off" : "Turn sound on"}
        </button>
        <button type="button" onClick={toggle} aria-label={name} className={round}><Icon className="size-5" aria-hidden /></button>
        <button type="button" onClick={widen} aria-label="Full screen" className={round}><Maximize className="size-5" aria-hidden /></button>
        <p aria-hidden="true" className="min-h-7 w-full text-lg text-soft md:ml-auto md:w-auto">{line}</p>
      </div>
      <p id="film-words" className="sr-only">The voice says: {SAID.map(([, words]) => words).join(" ")}</p>
    </div>
  );
}
