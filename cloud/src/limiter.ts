import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env.ts";
import {
  IP_LIMIT,
  RATE_WINDOW_MS,
  Serial,
  jsonResponse,
} from "./util.ts";

const SCHEMA = `
CREATE TABLE IF NOT EXISTS hits (
  ts INTEGER NOT NULL
);
`;

/**
 * Per-client-address limit for sign-in codes: 20/hour, keyed by IPv4 address
 * or IPv6 /64. One Durable Object per key.
 */
export class Limiter extends DurableObject<Env> {
  private serial = new Serial();
  private schemaReady = false;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.ensureSchema();
  }

  private ensureSchema(): void {
    if (this.schemaReady) return;
    this.ctx.storage.sql.exec(SCHEMA);
    this.schemaReady = true;
  }

  async fetch(request: Request): Promise<Response> {
    return this.serial.run(() => this.handle(request));
  }

  private async handle(request: Request): Promise<Response> {
    this.ensureSchema();
    const url = new URL(request.url);
    if (request.method !== "POST" || url.pathname !== "/hit") {
      return jsonResponse({ error: "not_found" }, 404);
    }
    let payload: { now?: unknown };
    try {
      payload = (await request.json()) as { now?: unknown };
    } catch {
      payload = {};
    }
    const now =
      typeof payload.now === "number" && Number.isFinite(payload.now)
        ? payload.now
        : Date.now();
    const allowed = this.hit(now);
    return jsonResponse({ allowed });
  }

  private hit(now: number): boolean {
    return this.ctx.storage.transactionSync(() => {
      const sql = this.ctx.storage.sql;
      sql.exec("DELETE FROM hits WHERE ts <= ?", now - RATE_WINDOW_MS);
      const row = sql.exec("SELECT COUNT(*) AS n FROM hits").toArray()[0] as
        | { n: number }
        | undefined;
      if ((row?.n ?? 0) >= IP_LIMIT) return false;
      sql.exec("INSERT INTO hits (ts) VALUES (?)", now);
      return true;
    });
  }
}

/**
 * Normalises CF-Connecting-IP to the limiter key: plain IPv4 (or a
 * normalised IPv6 /64). Missing or unparseable input maps to a shared key.
 */
export function clientAddressKey(raw: string | null): string {
  if (!raw) return "unknown";
  let address = raw.trim().toLowerCase();
  if (address === "") return "unknown";
  if (address.startsWith("[") && address.endsWith("]")) {
    address = address.slice(1, -1);
  }
  const zone = address.indexOf("%");
  if (zone !== -1) address = address.slice(0, zone);

  if (!address.includes(":")) {
    return `v4:${address}`;
  }

  // IPv4-mapped IPv6, e.g. ::ffff:192.0.2.1: treat as IPv4.
  const mapped = address.match(/^(?:0:){5}:?ffff:(\d+\.\d+\.\d+\.\d+)$/);
  if (mapped || address.startsWith("::ffff:")) {
    const v4 = mapped ? mapped[1] : address.slice("::ffff:".length);
    if (/^\d+\.\d+\.\d+\.\d+$/.test(v4)) return `v4:${v4}`;
  }

  const halves = address.split("::");
  if (halves.length > 2) return "unknown";
  const parsePart = (part: string): string[] | null => {
    if (part === "") return [];
    const pieces = part.split(":");
    const out: string[] = [];
    for (let i = 0; i < pieces.length; i++) {
      const piece = pieces[i];
      if (piece.includes(".")) {
        if (i !== pieces.length - 1) return null;
        const octets = piece.split(".");
        if (octets.length !== 4) return null;
        const nums = octets.map((o) => Number(o));
        if (nums.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) {
          return null;
        }
        out.push(((nums[0] << 8) | nums[1]).toString(16));
        out.push(((nums[2] << 8) | nums[3]).toString(16));
      } else {
        if (!/^[0-9a-f]{1,4}$/.test(piece)) return null;
        out.push(piece.replace(/^0+(?=.)/, ""));
      }
    }
    return out;
  };

  const left = parsePart(halves[0]);
  const right = halves.length === 2 ? parsePart(halves[1]) : [];
  if (left === null || right === null) return "unknown";
  const missing = 8 - left.length - right.length;
  if (halves.length === 1) {
    if (missing !== 0) return "unknown";
  } else if (missing < 0) {
    return "unknown";
  }
  const groups =
    halves.length === 1
      ? left
      : left.concat(new Array<string>(missing).fill("0"), right);
  if (groups.length !== 8) return "unknown";
  return `v6:${groups.slice(0, 4).map((g) => g || "0").join(":")}/64`;
}
