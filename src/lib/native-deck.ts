import { vaultPlaySrc } from "@/lib/app-vault";

type DeckBridge = {
  nativePlay?: (target: string, positionMs: number, autoplay: boolean) => void;
  nativePause?: () => void;
  nativeResume?: () => void;
  nativeSeek?: (positionMs: number) => void;
  nativeRate?: (rate: number) => void;
  nativeVolume?: (volume: number) => void;
  nativeStop?: () => void;
};

type DeckEvent = "ready" | "time" | "paused" | "ended" | "error";
type DeckListener = (event: DeckEvent, position: number, duration: number) => void;

let engaged = false;
let paused = true;
let generation = 0;
let listener: DeckListener | null = null;

function bridge(): DeckBridge | null {
  if (typeof window === "undefined") return null;
  const native = (window as unknown as { NightstandNative?: DeckBridge }).NightstandNative;
  if (!native?.nativePlay) return null;
  return native;
}

export function nativeDeckAvailable() {
  return bridge() !== null;
}

export function nativeEngaged() {
  return engaged;
}

export function nativePaused() {
  return paused;
}

export function onNativeDeck(next: DeckListener) {
  listener = next;
  return () => {
    if (listener === next) listener = null;
  };
}

export function nativeTarget(src: string | undefined, bookId: string, chapterId: string) {
  if (!bridge()) return null;
  if (src?.includes("__vox_audio")) {
    try {
      const url = new URL(src, "https://localhost");
      const content = url.searchParams.get("u");
      if (content?.startsWith("content:")) return content;
      const book = url.searchParams.get("v");
      const chapter = url.searchParams.get("c");
      if (book && chapter) return `vault:${book}\n${chapter}`;
    } catch {
      // Not a local address.
    }
  }
  if (vaultPlaySrc(bookId, chapterId)) return `vault:${bookId}\n${chapterId}`;
  return null;
}

function bind() {
  const target = window as unknown as {
    __narrivoxDeck?: (event: DeckEvent, positionMs: number, durationMs: number) => void;
  };
  target.__narrivoxDeck = (event, positionMs, durationMs) => {
    const position = Math.max(0, positionMs) / 1000;
    const duration = Math.max(0, durationMs) / 1000;
    if (event === "time") paused = false;
    if (event === "paused" || event === "ended" || event === "error") paused = true;
    if (event === "error" || event === "ended") engaged = event === "ended";
    listener?.(event, position, duration);
  };
}

export function playNative(target: string, seconds: number, autoplay: boolean) {
  const native = bridge();
  if (!native?.nativePlay) return false;
  bind();
  generation += 1;
  engaged = true;
  paused = !autoplay;
  native.nativePlay(target, Math.max(0, Math.round(seconds * 1000)), autoplay);
  return true;
}

export function pauseNative() {
  paused = true;
  bridge()?.nativePause?.();
}

export function resumeNative() {
  paused = false;
  bridge()?.nativeResume?.();
}

export function seekNative(seconds: number) {
  bridge()?.nativeSeek?.(Math.max(0, Math.round(seconds * 1000)));
}

export function rateNative(rate: number) {
  bridge()?.nativeRate?.(rate);
}

export function volumeNative(volume: number) {
  bridge()?.nativeVolume?.(volume);
}

export function stopNative() {
  engaged = false;
  paused = true;
  generation += 1;
  bridge()?.nativeStop?.();
}
