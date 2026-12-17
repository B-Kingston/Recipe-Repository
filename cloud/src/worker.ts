import type { Env } from "./env.ts";
import { clientAddressKey } from "./limiter.ts";
import {
  CODE_TTL_MS,
  base64urlDecode,
  base64urlEncode,
  errorResponse,
  hmacSha256Hex,
  isUuidV4,
  jsonResponse,
  randomBytes,
  randomCode,
  sha256Hex,
  sha256HexBytes,
  utf8ByteLength,
  utf8Decode,
  utf8Encode,
} from "./util.ts";

export { Account } from "./account.ts";
export { Identity } from "./identity.ts";
export { Limiter } from "./limiter.ts";

const MAX_AUTH_BODY_BYTES = 16 * 1024;

async function readJson(request: Request, maxBytes: number): Promise<unknown | null> {
  const lengthHeader = request.headers.get("content-length");
  if (lengthHeader !== null) {
    const length = Number(lengthHeader);
    if (Number.isFinite(length) && length > maxBytes) return null;
  }
  const text = await request.text();
  if (utf8ByteLength(text) > maxBytes) return null;
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function normalizeEmail(email: string): string {
  return email.trim().toLowerCase();
}

function emailLooksValid(email: string): boolean {
  if (email.length === 0 || email.length > 320) return false;
  if (/\s/.test(email)) return false;
  const at = email.indexOf("@");
  if (at <= 0 || at !== email.lastIndexOf("@") || at === email.length - 1) {
    return false;
  }
  return true;
}

function sanitizeDeviceName(value: unknown): string {
  if (typeof value !== "string") return "Device";
  const trimmed = value.trim().slice(0, 100);
  return trimmed.length > 0 ? trimmed : "Device";
}

async function sendCodeEmail(
  env: Env,
  to: string,
  code: string,
): Promise<void> {
  if (!env.RESEND_API_KEY || !env.RESEND_FROM) return;
  try {
    const response = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.RESEND_API_KEY}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        from: env.RESEND_FROM,
        to: [to],
        subject: "Your Recipe Repository code",
        text: `${code}\n\nIf you didn't ask, ignore this.`,
      }),
    });
    if (!response.ok) {
      // Never log the recipient or the code.
      console.error("resend send failed", response.status);
    }
  } catch {
    console.error("resend send failed");
  }
}

async function verifyTurnstile(
  env: Env,
  token: unknown,
  remoteIp: string | null,
): Promise<boolean> {
  if (!env.TURNSTILE_SECRET) return true;
  if (typeof token !== "string" || token.length === 0 || token.length > 2048) {
    return false;
  }
  try {
    const response = await fetch(
      "https://challenges.cloudflare.com/turnstile/v0/siteverify",
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          secret: env.TURNSTILE_SECRET,
          response: token,
          ...(remoteIp ? { remoteip: remoteIp } : {}),
        }),
      },
    );
    if (!response.ok) return false;
    const result = (await response.json()) as { success?: unknown };
    return result.success === true;
  } catch {
    return false;
  }
}

async function limiterAllowed(
  env: Env,
  ipKey: string,
  now: number,
): Promise<boolean> {
  try {
    const stub = env.LIMITER.get(env.LIMITER.idFromName(ipKey));
    const response = await stub.fetch("https://limiter.internal/hit", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ now }),
    });
    if (!response.ok) return true;
    const result = (await response.json()) as { allowed?: unknown };
    return result.allowed === true;
  } catch {
    return true;
  }
}

interface ParsedToken {
  accountId: string;
  tokenHash: string;
}

async function parseToken(
  authorization: string | null,
): Promise<ParsedToken | null> {
  if (!authorization) return null;
  const trimmed = authorization.trim();
  const match = /^Bearer[ \t]+(.+)$/i.exec(trimmed);
  if (!match) return null;
  const token = match[1].trim();
  const dot = token.indexOf(".");
  if (dot <= 0 || dot !== token.lastIndexOf(".")) return null;
  const accountPart = token.slice(0, dot);
  const secretPart = token.slice(dot + 1);
  const accountBytes = base64urlDecode(accountPart);
  if (!accountBytes) return null;
  let accountId: string;
  try {
    accountId = utf8Decode(accountBytes);
  } catch {
    return null;
  }
  if (!isUuidV4(accountId)) return null;
  const secret = base64urlDecode(secretPart);
  if (!secret || secret.length !== 32) return null;
  const tokenHash = await sha256HexBytes(secret);
  return { accountId, tokenHash };
}

async function authStart(request: Request, env: Env): Promise<Response> {
  const remoteIp = request.headers.get("cf-connecting-ip");
  const ipKey = clientAddressKey(remoteIp);
  const now = Date.now();
  const allowed = await limiterAllowed(env, ipKey, now);
  if (!allowed) {
    return errorResponse(429, "rate_limited", "Too many requests. Try again later.");
  }

  const payload = await readJson(request, MAX_AUTH_BODY_BYTES);
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    if (env.TURNSTILE_SECRET) {
      return errorResponse(403, "turnstile_failed", "Please complete the human check.");
    }
    return jsonResponse({}, 202);
  }
  const body = payload as { email?: unknown; turnstileToken?: unknown };

  if (env.TURNSTILE_SECRET) {
    const ok = await verifyTurnstile(env, body.turnstileToken, remoteIp);
    if (!ok) {
      return errorResponse(403, "turnstile_failed", "Please complete the human check.");
    }
  }

  if (typeof body.email !== "string") return jsonResponse({}, 202);
  const email = normalizeEmail(body.email);
  if (!emailLooksValid(email)) return jsonResponse({}, 202);
  if (!env.EMAIL_PEPPER) {
    return errorResponse(500, "internal", "Something went wrong.");
  }

  try {
    const idKey = await hmacSha256Hex(env.EMAIL_PEPPER, email);
    const code = randomCode();
    const codeHash = await sha256Hex(code);
    const expiresAt = now + CODE_TTL_MS;
    const stub = env.IDENTITY.get(env.IDENTITY.idFromName(idKey));
    const response = await stub.fetch("https://identity.internal/start", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ codeHash, expiresAt, now }),
    });
    if (!response.ok) return jsonResponse({}, 202);
    const result = (await response.json()) as { sent?: unknown };
    if (result.sent !== true) return jsonResponse({}, 202);
    await sendCodeEmail(env, email, code);
  } catch {
    console.error("auth start failed");
  }
  return jsonResponse({}, 202);
}

async function authVerify(request: Request, env: Env): Promise<Response> {
  const payload = await readJson(request, MAX_AUTH_BODY_BYTES);
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return errorResponse(400, "invalid_request", "Invalid request.");
  }
  const body = payload as {
    email?: unknown;
    code?: unknown;
    deviceName?: unknown;
  };
  if (typeof body.email !== "string" || typeof body.code !== "string") {
    return errorResponse(401, "bad_code", "That code is not valid or has expired.");
  }
  if (!env.EMAIL_PEPPER) {
    return errorResponse(500, "internal", "Something went wrong.");
  }
  const email = normalizeEmail(body.email);
  if (!emailLooksValid(email) || body.code.length === 0 || body.code.length > 64) {
    return errorResponse(401, "bad_code", "That code is not valid or has expired.");
  }
  const name = sanitizeDeviceName(body.deviceName);

  const idKey = await hmacSha256Hex(env.EMAIL_PEPPER, email);
  const codeHash = await sha256Hex(body.code);
  const newAccountId = crypto.randomUUID();
  const identityStub = env.IDENTITY.get(env.IDENTITY.idFromName(idKey));
  const verifyResponse = await identityStub.fetch(
    "https://identity.internal/verify",
    {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        codeHash,
        now: Date.now(),
        newAccountId,
      }),
    },
  );
  if (!verifyResponse.ok) {
    return errorResponse(500, "internal", "Something went wrong.");
  }
  const result = (await verifyResponse.json()) as {
    ok?: unknown;
    accountId?: unknown;
    isNew?: unknown;
  };
  if (
    result.ok !== true ||
    typeof result.accountId !== "string" ||
    !isUuidV4(result.accountId)
  ) {
    return errorResponse(401, "bad_code", "That code is not valid or has expired.");
  }
  const accountId = result.accountId;
  const isNew = result.isNew === true;

  const secret = randomBytes(32);
  const token =
    base64urlEncode(utf8Encode(accountId)) + "." + base64urlEncode(secret);
  const tokenHash = await sha256HexBytes(secret);
  const deviceId = crypto.randomUUID();

  const accountStub = env.ACCOUNT.get(env.ACCOUNT.idFromName(accountId));
  const accountResponse = await accountStub.fetch(
    "https://account.internal/internal/verify",
    {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        accountId,
        idKey,
        deviceId,
        tokenHash,
        name,
      }),
    },
  );
  if (!accountResponse.ok) {
    return errorResponse(500, "internal", "Something went wrong.");
  }
  return jsonResponse({ token, isNew });
}

async function routeAuthenticated(
  request: Request,
  env: Env,
  parsed: ParsedToken,
): Promise<Response> {
  const url = new URL(request.url);
  const headers = new Headers(request.headers);
  headers.set("x-token-hash", parsed.tokenHash);
  headers.set("x-account-id", parsed.accountId);
  const init: RequestInit = { method: request.method, headers };
  if (request.method !== "GET" && request.method !== "HEAD") {
    init.body = request.body;
  }
  const internal = new Request(
    `https://account.internal${url.pathname}${url.search}`,
    init,
  );
  const stub = env.ACCOUNT.get(env.ACCOUNT.idFromName(parsed.accountId));
  return stub.fetch(internal);
}

async function route(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname;
  const method = request.method;

  if (method === "GET" && path === "/healthz") {
    return new Response("ok", { status: 200 });
  }
  if (method === "POST" && path === "/v1/auth/start") {
    return authStart(request, env);
  }
  if (method === "POST" && path === "/v1/auth/verify") {
    return authVerify(request, env);
  }

  if (path.startsWith("/v1/")) {
    const parsed = await parseToken(request.headers.get("authorization"));
    if (!parsed) {
      return errorResponse(401, "unauthorized", "Sign in again to sync.");
    }
    return routeAuthenticated(request, env, parsed);
  }

  return errorResponse(404, "not_found", "Not found.");
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    try {
      return await route(request, env);
    } catch (error) {
      console.error(
        "cloud hub error:",
        error instanceof Error ? error.message : "unknown",
      );
      return errorResponse(500, "internal", "Something went wrong.");
    }
  },
};
