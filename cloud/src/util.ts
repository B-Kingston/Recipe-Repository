const encoder = new TextEncoder();
const decoder = new TextDecoder();

export const MAX_DOCS = 20_000;
export const MAX_TOTAL_BLOB_BYTES = 2 * 1024 * 1024 * 1024;
export const MAX_DOC_BYTES = 4 * 1024 * 1024;
export const MAX_BLOB_BYTES = 10 * 1024 * 1024;
export const MAX_BATCH_DOCS = 100;
export const MAX_BATCH_BYTES = 4 * 1024 * 1024;
export const MAX_PUSHES_PER_DAY = 2_000;
export const BLOB_GC_MS = 24 * 60 * 60 * 1000;
export const TOMBSTONE_HORIZON_MS = 180 * 24 * 60 * 60 * 1000;
export const ACCOUNT_INACTIVITY_MS = 365 * 24 * 60 * 60 * 1000;
export const ACTIVITY_TOUCH_MS = 24 * 60 * 60 * 1000;
export const CODE_TTL_MS = 10 * 60 * 1000;
export const ADDRESS_CODE_LIMIT = 5;
export const IP_LIMIT = 20;
export const RATE_WINDOW_MS = 60 * 60 * 1000;

export const VALID_KINDS = new Set(["recipe", "version", "note", "chat"]);

const UUID_V4_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const BLOB_ID_RE = /^[0-9a-f]{64}$/;
const B64URL_RE = /^[A-Za-z0-9_-]+$/;

export function isUuidV4(value: string): boolean {
  return UUID_V4_RE.test(value);
}

export function isBlobId(value: string): boolean {
  return BLOB_ID_RE.test(value);
}

export function utf8ByteLength(value: string): number {
  return encoder.encode(value).byteLength;
}

export function utf8Encode(value: string): Uint8Array {
  return encoder.encode(value);
}

export function utf8Decode(bytes: Uint8Array): string {
  return decoder.decode(bytes);
}

export function hexEncode(bytes: Uint8Array): string {
  let out = "";
  for (let i = 0; i < bytes.length; i++) {
    out += bytes[i].toString(16).padStart(2, "0");
  }
  return out;
}

export function base64urlEncode(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function base64urlDecode(value: string): Uint8Array | null {
  if (!B64URL_RE.test(value)) return null;
  const remainder = value.length % 4;
  if (remainder === 1) return null;
  const padded =
    value.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - remainder) % 4);
  try {
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i);
    }
    return bytes;
  } catch {
    return null;
  }
}

export async function sha256HexBytes(data: Uint8Array): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", data);
  return hexEncode(new Uint8Array(digest));
}

export async function sha256Hex(data: string): Promise<string> {
  return sha256HexBytes(utf8Encode(data));
}

let cachedPepper = "";
let cachedHmacKey: CryptoKey | null = null;

export async function hmacSha256Hex(pepper: string, message: string): Promise<string> {
  if (cachedHmacKey === null || cachedPepper !== pepper) {
    cachedHmacKey = await crypto.subtle.importKey(
      "raw",
      utf8Encode(pepper),
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"],
    );
    cachedPepper = pepper;
  }
  const mac = await crypto.subtle.sign(
    "HMAC",
    cachedHmacKey,
    utf8Encode(message),
  );
  return hexEncode(new Uint8Array(mac));
}

export function randomBytes(length: number): Uint8Array {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  return bytes;
}

export function randomCode(): string {
  // Rejection sampling for a uniform 8-digit code (00000000-99999999).
  const range = 100_000_000;
  const limit = Math.floor(0x1_0000_0000 / range) * range;
  const buf = new Uint32Array(1);
  while (true) {
    crypto.getRandomValues(buf);
    if (buf[0] < limit) {
      return String(buf[0] % range).padStart(8, "0");
    }
  }
}

export function stamp(): string {
  return new Date().toISOString();
}

export function utcDay(ms: number): string {
  return new Date(ms).toISOString().slice(0, 10);
}

export function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

export function errorResponse(
  status: number,
  code: string,
  message: string,
  extra?: Record<string, unknown>,
): Response {
  return jsonResponse({ code, message, ...(extra ?? {}) }, status);
}

export class Serial {
  private tail: Promise<void> = Promise.resolve();

  run<T>(fn: () => Promise<T>): Promise<T> {
    const previous = this.tail;
    let release: () => void = () => {};
    this.tail = new Promise<void>((resolve) => {
      release = resolve;
    });
    return (async () => {
      await previous;
      try {
        return await fn();
      } finally {
        release();
      }
    })();
  }
}
