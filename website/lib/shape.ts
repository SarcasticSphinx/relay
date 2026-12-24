/**
 * Hungry Void's black shape, as the Android app draws it (Bar in Ring.java). All distances are in dp from the middle of the camera.
 */
export const HOLE = 11, RING = 14.5, BODY = 17.5, LOUD = 20.5;
const NARROW = 12.5, CURVE = 6, BUTTON = 13, AROUND = 16, WORDS = 25;
export const PLACE = 42.5, SIGN = 34;

/** One of the two sides: how far out its end is, how fast it moves, and where it should be. */
export class Side {
  out = 0;
  speed = 0;
  to = 0;
  end = NARROW;
  back = false;

  /** Where the end belongs for these contents. */
  fit(words: number, button: boolean, sign: boolean) {
    this.end = button ? AROUND : NARROW;
    this.to = button ? (words > 0 ? WORDS + words + 7 + BUTTON : PLACE) : sign ? SIGN : words > 0 ? WORDS + words + 7.5 - NARROW : 0;
  }

  /** Out with a small bounce, and back in as softly. */
  step(goal: number, dt: number) {
    this.back = goal < this.out && goal === 0;
    for (let i = 0; i < 4; i++) {
      this.speed += (((goal - this.out) * (this.back ? 260 : 300) - this.speed * (this.back ? 28 : 25)) * dt) / 4;
      this.out += (this.speed * dt) / 4;
    }
    if (this.out < 0 || (Math.abs(goal - this.out) < 0.05 && Math.abs(this.speed) < 0.5)) {
      this.out = Math.abs(goal - this.out) < 0.05 ? goal : 0;
      this.speed = 0;
    }
  }

  /** How well its contents can be seen. */
  seen() {
    if (this.to === 0) return 0;
    const far = this.out / this.to;
    return Math.max(0, Math.min(1, this.back ? (far - 0.6) / 0.35 : (far - 0.6) / 0.35));
  }
}

/** A value that starts and stops softly on its way to the next one, and can change its mind on the way. */
export class Soft {
  at = 0;
  speed = 0;

  /** Returns whether it still moves. */
  step(goal: number, dt: number, jump = false) {
    // The exact answer for a spring that doesn't bounce, so that it is the same at any frame rate.
    const pull = 13, off = this.at - goal, push = (this.speed + pull * off) * dt, left = Math.exp(-pull * dt);
    this.at = goal + (off + push) * left;
    this.speed = (this.speed - pull * push) * left;
    if (!jump && (Math.abs(this.at - goal) > 0.0005 || Math.abs(this.speed) > 0.005)) return true;
    this.at = goal;
    this.speed = 0;
    return false;
  }
}

/** How far from the middle of a circle the curve from it to a line `h` away ends. */
const reach = (r: number, h: number) => Math.sqrt(Math.max(0, (r + CURVE) ** 2 - (h + CURVE) ** 2));
const deg = (up: number, along: number) => (Math.atan2(up, along) * 180) / Math.PI;

/** Half the height of the narrow part, the radius of the end, and how much of the way the two curves take. */
function curves(s: Side, body: number) {
  let h = NARROW, r = s.end;
  if (s.out < reach(body, r)) {
    // Not far enough out for a narrow part: a round end that grows out of the camera.
    h = r = Math.sqrt((body + CURVE) ** 2 - s.out ** 2) - CURVE;
  } else if (reach(body, h) + reach(r, h) > s.out) {
    let low = h, high = r;
    for (let i = 0; i < 16; i++) {
      h = (low + high) / 2;
      if (reach(body, h) + reach(r, h) > s.out) low = h;
      else high = h;
    }
    h = high;
  }
  return [h, r, reach(body, h), reach(r, h)] as const;
}

export function outline(left: Side, right: Side, body: number) {
  let d = "";
  const bend = (cx: number, cy: number, r: number, from: number, sweep: number) => {
    const at = (a: number) => `${(cx + r * Math.cos((a * Math.PI) / 180)).toFixed(2)} ${(cy + r * Math.sin((a * Math.PI) / 180)).toFixed(2)}`;
    d += `${d ? "L" : "M"}${at(from)}`;
    // In halves, because one arc can't go all the way around.
    for (const part of [0.5, 1]) d += `A${r.toFixed(2)} ${r.toFixed(2)} 0 0 ${sweep > 0 ? 1 : 0} ${at(from + sweep * part)}`;
  };
  const half = (s: Side, other: Side, way: 1 | -1) => {
    const [h, r, into, near] = curves(s, body), o = curves(other, body);
    const turn = way === 1 ? 180 : 0, g = -way, start = deg(h + CURVE, into), end = deg(h + CURVE, near);
    bend(g * into, -g * (h + CURVE), CURVE, turn + 180 - start, start - 90);
    bend(g * (s.out - near), -g * (h + CURVE), CURVE, turn + 90, end - 90);
    bend(g * s.out, 0, r, turn + 180 + end, 360 - 2 * end);
    bend(g * (s.out - near), g * (h + CURVE), CURVE, turn - end, end - 90);
    bend(g * into, g * (h + CURVE), CURVE, turn - 90, start - 90);
    bend(0, 0, body, turn + start, 180 - start - deg(o[0] + CURVE, o[2]));
  };
  half(left, right, 1);
  half(right, left, -1);
  return d + "Z";
}

const WAVES = [7, 9, 11, 14, 18], TURN = [0.9, -1.3, 1.7, -2.1, 2.6], HIGH = [1.7, 1, 0.7, 0.45, 0.3];

/** A part of the ring, pushed out and in by the notes: low ones make a few wide waves, high ones many small ones. */
export function waves(notes: number[], from: number, to: number, time: number) {
  let d = "";
  const steps = Math.max(1, Math.ceil((to - from) * 180));
  for (let i = 0; i <= steps; i++) {
    const at = Math.PI * 2 * (from + ((to - from) * i) / steps);
    let r = RING + 0.8 * notes[0];
    for (let g = 0; g < 5; g++) r += notes[g] * HIGH[g] * Math.sin(WAVES[g] * at + time * TURN[g]);
    r = Math.max(HOLE + 1.3, Math.min(RING + 3.7, r));
    d += `${d ? "L" : "M"}${(r * Math.sin(at)).toFixed(2)} ${(-r * Math.cos(at)).toFixed(2)}`;
  }
  return d;
}

/** A part of a circle, clockwise from the top. */
export function arc(part: number, r = RING, from = 0) {
  const at = (p: number) => `${(r * Math.sin(2 * Math.PI * p)).toFixed(2)} ${(-r * Math.cos(2 * Math.PI * p)).toFixed(2)}`;
  const p = Math.max(0.0001, Math.min(0.9999, part));
  return `M${at(from)}A${r} ${r} 0 0 1 ${at(from + p / 2)}A${r} ${r} 0 0 1 ${at(from + p)}`;
}

/**
 * How loud a short tune is, from low notes to high ones. The website plays no sound, so this stands in for what the app hears: a
 * kick, a snare, hats and a bass line, each of which starts hard and fades.
 */
export function tune(time: number) {
  const beat = time * 1.9, step = Math.floor(beat * 2), half = beat * 2 - step;
  const chance = (n: number) => Math.abs(Math.sin(n * 127.1 + 11.7) * 43758.5) % 1;
  const kick = step % 4 === 0 || step % 8 === 5 ? Math.exp(-3.5 * half) : 0, snare = step % 4 === 2 ? Math.exp(-4 * half) : 0;
  const bass = (0.35 + 0.5 * chance(step >> 1)) * Math.exp(-1.1 * ((beat * 2) % 2));
  return [Math.max(kick, bass * 0.8), bass, 0.75 * snare + 0.4 * chance(step) * Math.exp(-2 * half), 0.6 * snare + 0.3 * chance(step + 9), (0.3 + 0.6 * chance(step + 5)) * Math.exp(-5 * half)];
}
