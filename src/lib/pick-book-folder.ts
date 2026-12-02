import { folderNameFromRelative, isChapterAudio, isDirectFolderFile } from "@/lib/folder-import";

export type PickedFolder =
  | { ok: true; folderName: string; files: File[] }
  | { ok: false; cancelled: boolean; error: string; useInput?: boolean };

type NativeFolder = {
  pickBookFolder: () => void;
  folderAudioCount: () => number;
  folderAudioName: (index: number) => string;
  folderAudioSize: (index: number) => string;
  folderAudioUri?: (index: number) => string;
  folderName: () => string;
  folderAudioChunk: (index: number, offset: number, length: number) => string;
  releaseFolderImport: () => void;
};

type DirectoryHandle = {
  name: string;
  entries: () => AsyncIterable<[string, { kind: string; getFile: () => Promise<File> }]>;
};

function nativeFolder(): NativeFolder | null {
  if (typeof window === "undefined") return null;
  const native = (window as unknown as { NightstandNative?: Partial<NativeFolder> }).NightstandNative;
  if (!native?.pickBookFolder || !native.folderAudioChunk || !native.releaseFolderImport) return null;
  return native as NativeFolder;
}

function isAudio(file: File) {
  return isChapterAudio(file.name);
}

function mimeFor(name: string) {
  if (/\.(m4a|m4b)$/i.test(name)) return "audio/mp4";
  return "audio/mpeg";
}

function bytesFromBase64(value: string) {
  const binary = atob(value);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
  return bytes.buffer;
}

function hasDirectoryPicker() {
  return typeof (window as unknown as { showDirectoryPicker?: unknown }).showDirectoryPicker === "function";
}

function isEmbeddedFrame() {
  if (typeof window === "undefined") return false;
  try {
    return window.self !== window.top;
  } catch {
    return true;
  }
}

export async function pickAudioFiles(): Promise<
  { ok: true; files: File[] } | { ok: false; cancelled: boolean }
> {
  const native = (window as unknown as { NightstandNative?: {
    pickAudioFiles?: () => void;
    audioPickCount?: () => number;
    audioPickName?: (index: number) => string;
    audioPickUri?: (index: number) => string;
    releaseAudioPick?: () => void;
  } }).NightstandNative;
  if (!native?.pickAudioFiles || !native.audioPickUri || !native.releaseAudioPick) {
    return { ok: false, cancelled: false };
  }
  const picked = await new Promise<boolean>((resolve) => {
    const target = window as unknown as { __narrivoxAudioPicked?: (ok: boolean) => void };
    target.__narrivoxAudioPicked = (ok) => {
      delete target.__narrivoxAudioPicked;
      resolve(ok);
    };
    native.pickAudioFiles?.();
  });
  if (!picked) return { ok: false, cancelled: true };
  try {
    const count = native.audioPickCount?.() ?? 0;
    const files: File[] = [];
    for (let index = 0; index < count; index += 1) {
      const name = native.audioPickName?.(index) ?? "";
      const uri = native.audioPickUri(index);
      if (!name || !uri.startsWith("content:")) continue;
      const file = new File([], name, { type: mimeFor(name) });
      Object.defineProperty(file, "sourceUri", { value: uri });
      files.push(file);
    }
    if (files.length === 0) return { ok: false, cancelled: false };
    return { ok: true, files };
  } finally {
    native.releaseAudioPick();
  }
}

export function readLinkedTags(uri: string): Promise<{
  title?: string;
  artist?: string;
  album?: string;
  albumArtist?: string;
  picture?: Blob;
}> {
  const native = (window as unknown as {
    NightstandNative?: { readEmbeddedCover?: (uri: string) => void };
  }).NightstandNative;
  if (!native?.readEmbeddedCover || !uri.startsWith("content:")) return Promise.resolve({});
  return new Promise((resolve) => {
    const target = window as unknown as { __narrivoxCover?: (raw: string) => void };
    const finish = (value: {
      title?: string;
      artist?: string;
      album?: string;
      albumArtist?: string;
      picture?: Blob;
    }) => {
      window.clearTimeout(timer);
      delete target.__narrivoxCover;
      resolve(value);
    };
    const timer = window.setTimeout(() => finish({}), 12000);
    target.__narrivoxCover = (raw) => {
      if (!raw) {
        finish({});
        return;
      }
      try {
        const parsed = JSON.parse(raw) as {
          title?: unknown;
          artist?: unknown;
          album?: unknown;
          albumArtist?: unknown;
          mime?: unknown;
          picture?: unknown;
        };
        const text = (value: unknown) => (typeof value === "string" && value.trim() ? value.trim() : undefined);
        const picture =
          typeof parsed.picture === "string" && parsed.picture
            ? blobFromBase64(parsed.picture, text(parsed.mime) || "image/jpeg")
            : undefined;
        finish({
          title: text(parsed.title),
          artist: text(parsed.artist),
          album: text(parsed.album),
          albumArtist: text(parsed.albumArtist),
          picture,
        });
      } catch {
        finish({});
      }
    };
    native.readEmbeddedCover?.(uri);
  });
}

function blobFromBase64(data: string, mime: string) {
  const binary = atob(data);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
  return new Blob([bytes], { type: mime });
}

export function folderPickerKind(): "native" | "browser" | "input" {
  if (typeof window === "undefined") return "input";
  if (nativeFolder()) return "native";
  // The preview iframe rejects showDirectoryPicker, and a fallback click after
  // that rejection is no longer a user gesture, so the dialog never opens.
  if (isEmbeddedFrame() || !hasDirectoryPicker()) return "input";
  return "browser";
}

async function readNativeFolder(onProgress: (message: string) => void): Promise<PickedFolder> {
  const native = nativeFolder();
  if (!native) return { ok: false, cancelled: false, error: "This device can't choose a folder." };
  const picked = await new Promise<boolean>((resolve) => {
    const target = window as unknown as {
      __narrivoxFolderPicked?: (ok: boolean) => void;
      __narrivoxFolderProgress?: (done: number, total: number) => void;
    };
    target.__narrivoxFolderProgress = (done, total) => onProgress(`Reading ${done} of ${total}…`);
    target.__narrivoxFolderPicked = (ok) => {
      delete target.__narrivoxFolderPicked;
      delete target.__narrivoxFolderProgress;
      resolve(ok);
    };
    native.pickBookFolder();
  });
  if (!picked) return { ok: false, cancelled: true, error: "" };
  try {
    const count = native.folderAudioCount();
    const folderName = native.folderName();
    const files: File[] = [];
    if (native.folderAudioUri) {
      for (let index = 0; index < count; index += 1) {
        const name = native.folderAudioName(index);
        const uri = native.folderAudioUri(index);
        if (!name || !uri.startsWith("content:")) {
          return { ok: false, cancelled: false, error: "That folder couldn't be read." };
        }
        const file = new File([], name, { type: mimeFor(name) });
        Object.defineProperty(file, "sourceUri", { value: uri });
        files.push(file);
      }
      return { ok: true, folderName, files };
    }
    const chunk = 128 * 1024;
    for (let index = 0; index < count; index += 1) {
      onProgress(`Copying ${index + 1} of ${count}…`);
      const name = native.folderAudioName(index);
      const size = Number(native.folderAudioSize(index));
      const parts: ArrayBuffer[] = [];
      for (let offset = 0; offset < size; offset += chunk) {
        const encoded = native.folderAudioChunk(index, offset, Math.min(chunk, size - offset));
        if (!encoded) return { ok: false, cancelled: false, error: "That folder couldn't be read." };
        parts.push(bytesFromBase64(encoded));
      }
      files.push(new File(parts, name, { type: mimeFor(name) }));
    }
    return { ok: true, folderName, files };
  } finally {
    native.releaseFolderImport();
  }
}

async function readBrowserFolder(): Promise<PickedFolder> {
  const picker = (
    window as unknown as {
      showDirectoryPicker?: (options: { mode: "read" }) => Promise<DirectoryHandle>;
    }
  ).showDirectoryPicker;
  if (!picker) return { ok: false, cancelled: false, error: "This browser can't choose a folder." };
  try {
    const directory = await picker({ mode: "read" });
    const files: File[] = [];
    for await (const [, handle] of directory.entries()) {
      if (handle.kind !== "file") continue;
      const file = await handle.getFile();
      if (isAudio(file)) files.push(file);
    }
    return { ok: true, folderName: directory.name, files };
  } catch (error) {
    if (error instanceof DOMException && error.name === "AbortError") {
      return { ok: false, cancelled: true, error: "" };
    }
    if (error instanceof DOMException && (error.name === "SecurityError" || error.name === "NotAllowedError")) {
      return { ok: false, cancelled: false, error: "", useInput: true };
    }
    return { ok: false, cancelled: false, error: "That folder couldn't be opened." };
  }
}

export function directAudioFromInput(files: File[]) {
  const folderName = folderNameFromRelative(files[0]?.webkitRelativePath ?? "");
  const direct = files.filter((file) => isDirectFolderFile(file.webkitRelativePath || "") && isAudio(file));
  return { folderName, files: direct };
}

export async function pickBookFolder(onProgress: (message: string) => void): Promise<PickedFolder> {
  if (nativeFolder()) return readNativeFolder(onProgress);
  return readBrowserFolder();
}
