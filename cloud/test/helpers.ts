import { env } from "cloudflare:workers";
import { expect } from "vitest";
import worker from "../src/worker.ts";

export interface SentMail {
  to: string[];
  subject: string;
  text: string;
  from: string;
  authorization: string | null;
}

export interface ResendMock {
  sent: SentMail[];
  clear(): void;
  restore(): void;
  lastCode(): string;
}

const realFetch = globalThis.fetch;

export function extractCode(text: string): string {
  const match = /\b(\d{8})\b/.exec(text);
  if (!match) throw new Error("No code in email body");
  return match[1];
}

export function installResendMock(): ResendMock {
  const sent: SentMail[] = [];
  globalThis.fetch = (async (
    input: RequestInfo | URL,
    init?: RequestInit,
  ): Promise<Response> => {
    const url =
      typeof input === "string"
        ? input
        : input instanceof Request
          ? input.url
          : input.toString();
    if (url !== "https://api.resend.com/emails") {
      throw new Error(`Unexpected fetch to ${url}`);
    }
    const request = input instanceof Request ? input : new Request(url, init);
    const body = (await request.clone().json()) as {
      from: string;
      to: string[];
      subject: string;
      text: string;
    };
    const headers =
      init?.headers !== undefined ? new Headers(init.headers) : request.headers;
    sent.push({
      to: body.to,
      subject: body.subject,
      text: body.text,
      from: body.from,
      authorization: headers.get("authorization"),
    });
    return new Response(JSON.stringify({ id: "test-email-id" }), {
      status: 200,
      headers: { "content-type": "application/json" },
    });
  }) as typeof fetch;

  return {
    sent,
    clear() {
      sent.length = 0;
    },
    restore() {
      globalThis.fetch = realFetch;
    },
    lastCode() {
      if (sent.length === 0) throw new Error("No email was sent");
      return extractCode(sent[sent.length - 1].text);
    },
  };
}

let ipCounter = 1;

export function nextIp(): string {
  const n = ipCounter++;
  return `10.${(n >> 16) & 255}.${(n >> 8) & 255}.${n & 255 || 1}`;
}

export function appFetch(path: string, init?: RequestInit): Promise<Response> {
  return worker.fetch(new Request(`https://hub.test${path}`, init), env);
}

export interface StartOptions {
  ip?: string;
  headers?: Record<string, string>;
  body?: unknown;
}

export function startAuth(email: string, options: StartOptions = {}): Promise<Response> {
  const headers: Record<string, string> = {
    "content-type": "application/json",
    "cf-connecting-ip": options.ip ?? nextIp(),
    ...(options.headers ?? {}),
  };
  const body = options.body ?? { email };
  return appFetch("/v1/auth/start", {
    method: "POST",
    headers,
    body: JSON.stringify(body),
  });
}

export function verifyCode(
  email: string,
  code: string,
  deviceName = "Test device",
): Promise<Response> {
  return appFetch("/v1/auth/verify", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ email, code, deviceName }),
  });
}

export function authHeaders(token: string): Record<string, string> {
  return { authorization: `Bearer ${token}` };
}

export function decodeAccountId(token: string): string {
  const part = token.split(".")[0];
  const padded =
    part.replace(/-/g, "+").replace(/_/g, "/") +
    "=".repeat((4 - (part.length % 4)) % 4);
  const binary = atob(padded);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return new TextDecoder().decode(bytes);
}

export interface SignInResult {
  token: string;
  isNew: boolean;
  accountId: string;
  code: string;
  mail: SentMail;
}

export async function signIn(
  resend: ResendMock,
  email: string,
  deviceName = "Test device",
): Promise<SignInResult> {
  const before = resend.sent.length;
  const start = await startAuth(email);
  expect(start.status).toBe(202);
  expect(resend.sent.length).toBe(before + 1);
  const mail = resend.sent[before];
  const code = extractCode(mail.text);
  const verify = await verifyCode(email, code, deviceName);
  expect(verify.status).toBe(200);
  const data = (await verify.json()) as { token: string; isNew: boolean };
  return {
    token: data.token,
    isNew: data.isNew,
    accountId: decodeAccountId(data.token),
    code,
    mail,
  };
}

export let emailCounter = 1;

export function uniqueEmail(prefix = "user"): string {
  return `${prefix}-${emailCounter++}@example.test`;
}

export interface PushDoc {
  id: string;
  kind: string;
  baseRev: number;
  deleted: boolean;
  blobs: string[];
  body: string | null;
}

export function makeDoc(
  id: string,
  overrides: Partial<PushDoc> = {},
): PushDoc {
  return {
    id,
    kind: "recipe",
    baseRev: 0,
    deleted: false,
    blobs: [],
    body: "QUJD",
    ...overrides,
  };
}

export function pushDocs(
  token: string,
  docs: unknown[],
): Promise<Response> {
  return appFetch("/v1/push", {
    method: "POST",
    headers: {
      ...authHeaders(token),
      "content-type": "application/json",
    },
    body: JSON.stringify({ docs }),
  });
}

export function changes(
  token: string,
  query = "",
): Promise<Response> {
  return appFetch(`/v1/changes${query}`, {
    headers: authHeaders(token),
  });
}

export function putBlob(
  token: string,
  blobId: string,
  bytes: Uint8Array,
): Promise<Response> {
  return appFetch(`/v1/blobs/${blobId}`, {
    method: "PUT",
    headers: {
      ...authHeaders(token),
      "content-type": "application/octet-stream",
    },
    body: bytes,
  });
}

export function getBlob(token: string, blobId: string): Promise<Response> {
  return appFetch(`/v1/blobs/${blobId}`, {
    headers: authHeaders(token),
  });
}

export function headBlob(token: string, blobId: string): Promise<Response> {
  return appFetch(`/v1/blobs/${blobId}`, {
    method: "HEAD",
    headers: authHeaders(token),
  });
}

export function b64(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

export function wrappedKey(): {
  alg: string;
  salt: string;
  m: number;
  t: number;
  p: number;
  nonce: string;
  ct: string;
} {
  return {
    alg: "argon2id-aes256gcm",
    salt: b64(new Uint8Array(16)),
    m: 65536,
    t: 3,
    p: 1,
    nonce: b64(new Uint8Array(12)),
    ct: b64(new Uint8Array(32)),
  };
}

export async function errorCode(response: Response): Promise<string> {
  const body = (await response.json()) as { code?: string };
  return body.code ?? "";
}
