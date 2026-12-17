import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env.ts";
import {
  ACCOUNT_INACTIVITY_MS,
  ACTIVITY_TOUCH_MS,
  BLOB_GC_MS,
  MAX_BATCH_BYTES,
  MAX_BATCH_DOCS,
  MAX_BLOB_BYTES,
  MAX_DOCS,
  MAX_DOC_BYTES,
  MAX_PUSHES_PER_DAY,
  MAX_TOTAL_BLOB_BYTES,
  Serial,
  TOMBSTONE_HORIZON_MS,
  VALID_KINDS,
  errorResponse,
  isBlobId,
  isUuidV4,
  jsonResponse,
  stamp,
  utcDay,
  utf8ByteLength,
} from "./util.ts";

const SCHEMA = `
CREATE TABLE IF NOT EXISTS docs (
  id TEXT PRIMARY KEY,
  kind TEXT,
  rev INTEGER,
  deleted INTEGER,
  blobs TEXT,
  body BLOB,
  updated_at TEXT
);
CREATE INDEX IF NOT EXISTS docs_rev ON docs(rev);
CREATE TABLE IF NOT EXISTS blobs (
  id TEXT PRIMARY KEY,
  size INTEGER,
  refs INTEGER,
  created_at TEXT
);
CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  token_hash TEXT UNIQUE,
  name TEXT,
  created_at TEXT,
  last_seen_at TEXT
);
CREATE TABLE IF NOT EXISTS identities (
  id_key TEXT PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS meta (
  key TEXT PRIMARY KEY,
  value TEXT
);
`;

interface DocRow {
  id: string;
  kind: string;
  rev: number;
  deleted: number;
  blobs: string;
  body: string | null;
  updated_at?: string;
}

interface DeviceRow {
  id: string;
  token_hash: string;
  name: string;
  created_at: string;
  last_seen_at: string;
}

interface BlobRow {
  id: string;
  size: number;
  refs: number;
  created_at: string;
}

interface PushDoc {
  id: string;
  kind: string;
  baseRev: number;
  deleted: boolean;
  blobs: string[];
  body: string | null;
}

type PushOutcome = { error: Response } | { revs: Record<string, number> };

interface WrappedKey {
  alg: string;
  salt: string;
  m: number;
  t: number;
  p: number;
  nonce: string;
  ct: string;
}

function parseBlobList(raw: string | null): string[] {
  if (!raw) return [];
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed.filter((item): item is string => typeof item === "string");
  } catch {
    return [];
  }
}

function decodeBase64(value: string): Uint8Array | null {
  if (typeof value !== "string") return null;
  const normalised = value.trim().replace(/-/g, "+").replace(/_/g, "/");
  if (!/^[A-Za-z0-9+/]*={0,2}$/.test(normalised)) return null;
  const remainder = normalised.length % 4;
  if (remainder === 1) return null;
  const padded =
    normalised + "=".repeat((4 - remainder) % 4);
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

function validateWrappedKey(value: unknown): WrappedKey | null | undefined {
  if (value === null) return null;
  if (typeof value !== "object" || value === undefined || Array.isArray(value)) {
    return undefined;
  }
  const obj = value as Record<string, unknown>;
  const { alg, salt, m, t, p, nonce, ct } = obj;
  if (alg !== "argon2id-aes256gcm") return undefined;
  if (typeof salt !== "string" || typeof nonce !== "string" || typeof ct !== "string") {
    return undefined;
  }
  if (
    !Number.isSafeInteger(m) ||
    !Number.isSafeInteger(t) ||
    !Number.isSafeInteger(p) ||
    (m as number) <= 0 ||
    (t as number) <= 0 ||
    (p as number) <= 0
  ) {
    return undefined;
  }
  const saltBytes = decodeBase64(salt);
  const nonceBytes = decodeBase64(nonce);
  const ctBytes = decodeBase64(ct);
  if (!saltBytes || saltBytes.length !== 16) return undefined;
  if (!nonceBytes || nonceBytes.length !== 12) return undefined;
  // AES-GCM ciphertext includes a 16-byte tag.
  if (!ctBytes || ctBytes.length < 16 || ctBytes.length > 4096) return undefined;
  return {
    alg: "argon2id-aes256gcm",
    salt,
    m: m as number,
    t: t as number,
    p: p as number,
    nonce,
    ct,
  };
}

/**
 * One object per cloud account. Holds the encrypted documents, device tokens,
 * blob refcounts, identity hashes, wrapped library key and meta counters.
 */
export class Account extends DurableObject<Env> {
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

  private sql(): SqlStorage {
    return this.ctx.storage.sql;
  }

  private getMeta(key: string): string | null {
    const rows = this.sql()
      .exec<{ value: string }>("SELECT value FROM meta WHERE key = ?", key)
      .toArray();
    return rows.length > 0 ? rows[0].value : null;
  }

  private setMeta(key: string, value: string | null): void {
    const sql = this.sql();
    if (value === null) {
      sql.exec("DELETE FROM meta WHERE key = ?", key);
    } else {
      sql.exec(
        "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        key,
        value,
      );
    }
  }

  async fetch(request: Request): Promise<Response> {
    return this.serial.run(() => this.handle(request));
  }

  private async handle(request: Request): Promise<Response> {
    this.ensureSchema();
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    if (path === "/internal/verify" && method === "POST") {
      return this.handleInternalVerify(request);
    }

    const auth = this.authenticate(request);
    if (auth instanceof Response) return auth;
    const device = auth;
    await this.touchActivity();

    if (path === "/v1/account") {
      if (method === "GET") return this.getAccount();
      if (method === "DELETE") return this.deleteAccount(device);
    }
    if (path === "/v1/key") {
      if (method === "GET") return this.getKey();
      if (method === "PUT") return this.putKey(request);
    }
    if (path === "/v1/devices" && method === "GET") {
      return this.listDevices(device);
    }
    if (path.startsWith("/v1/devices/") && method === "DELETE") {
      const id = path.slice("/v1/devices/".length);
      if (id.length > 0 && !id.includes("/")) {
        return this.deleteDevice(id);
      }
    }
    if (path === "/v1/device" && method === "DELETE") {
      return this.deleteDevice(device.id);
    }
    if (path === "/v1/changes" && method === "GET") {
      return this.getChanges(url);
    }
    if (path === "/v1/push" && method === "POST") {
      return this.push(request);
    }
    if (path.startsWith("/v1/blobs/")) {
      const id = path.slice("/v1/blobs/".length);
      if (id.length > 0 && !id.includes("/")) {
        if (method === "PUT") return this.putBlob(request, id);
        if (method === "HEAD") return this.headBlob(id);
        if (method === "GET") return this.getBlob(id);
      }
    }
    if (path === "/v1/live" && method === "GET") {
      return this.openLive(request, device);
    }

    return errorResponse(404, "not_found", "Not found.");
  }

  private async handleInternalVerify(request: Request): Promise<Response> {
    let body: {
      accountId?: unknown;
      idKey?: unknown;
      deviceId?: unknown;
      tokenHash?: unknown;
      name?: unknown;
    };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return errorResponse(400, "invalid_request", "Invalid request.");
    }
    if (
      !body ||
      typeof body.accountId !== "string" ||
      !isUuidV4(body.accountId) ||
      typeof body.idKey !== "string" ||
      body.idKey.length === 0 ||
      typeof body.deviceId !== "string" ||
      !isUuidV4(body.deviceId) ||
      typeof body.tokenHash !== "string" ||
      !/^[0-9a-f]{64}$/.test(body.tokenHash) ||
      typeof body.name !== "string"
    ) {
      return errorResponse(400, "invalid_request", "Invalid request.");
    }
    const now = stamp();
    const result = this.ctx.storage.transactionSync(() => {
      const sql = this.sql();
      if (this.getMeta("deleted") === "1") return false;
      const existingAccount = this.getMeta("account_id");
      if (existingAccount !== null && existingAccount !== body.accountId) {
        return false;
      }
      if (existingAccount === null) {
        this.setMeta("account_id", body.accountId as string);
        this.setMeta("rev", "0");
        this.setMeta("blob_bytes", "0");
        this.setMeta("push_day", utcDay(Date.now()));
        this.setMeta("push_count", "0");
      }
      this.setMeta("last_active_at", now);
      sql.exec(
        "INSERT INTO devices (id, token_hash, name, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?)",
        body.deviceId as string,
        body.tokenHash as string,
        body.name as string,
        now,
        now,
      );
      sql.exec(
        "INSERT INTO identities (id_key) VALUES (?) ON CONFLICT(id_key) DO NOTHING",
        body.idKey as string,
      );
      return true;
    });
    if (!result) {
      return errorResponse(410, "account_deleted", "Your cloud account was deleted.");
    }
    await this.scheduleNextAlarm();
    return jsonResponse({ ok: true });
  }

  private async touchActivity(): Promise<void> {
    const nowMs = Date.now();
    const raw = this.getMeta("last_active_at");
    const last = raw === null ? Number.NaN : Date.parse(raw);
    if (!Number.isFinite(last) || nowMs - last >= ACTIVITY_TOUCH_MS) {
      this.setMeta("last_active_at", stamp());
      await this.scheduleNextAlarm();
    }
  }

  private authenticate(request: Request): DeviceRow | Response {
    const tokenHash = request.headers.get("x-token-hash");
    if (!tokenHash || !/^[0-9a-f]{64}$/.test(tokenHash)) {
      return errorResponse(401, "unauthorized", "Sign in again to sync.");
    }
    if (this.getMeta("deleted") === "1" || this.getMeta("account_id") === null) {
      return errorResponse(
        410,
        "account_deleted",
        "Your cloud account was deleted.",
      );
    }
    const rows = this.sql()
      .exec<DeviceRow & Record<string, SqlStorageValue>>(
        "SELECT id, token_hash, name, created_at, last_seen_at FROM devices WHERE token_hash = ?",
        tokenHash,
      )
      .toArray();
    if (rows.length === 0) {
      return errorResponse(401, "unauthorized", "Sign in again to sync.");
    }
    const device = rows[0];
    const nowMs = Date.now();
    const lastMs = Date.parse(device.last_seen_at);
    if (!Number.isFinite(lastMs) || nowMs - lastMs >= 60_000) {
      const seen = stamp();
      this.sql().exec(
        "UPDATE devices SET last_seen_at = ? WHERE id = ?",
        seen,
        device.id,
      );
      device.last_seen_at = seen;
    }
    return device;
  }

  private getAccount(): Response {
    const sql = this.sql();
    const countRow = sql
      .exec<{ n: number }>("SELECT COUNT(*) AS n FROM devices")
      .toArray()[0];
    const devices = countRow?.n ?? 0;
    const wrapped = this.getMeta("wrapped_key");
    const notice = this.getMeta("notice");
    return jsonResponse({
      devices,
      hasPassphrase: wrapped !== null,
      notice: notice === null ? null : notice,
    });
  }

  private clearAccountStorage(): void {
    const sql = this.sql();
    const accountId = this.getMeta("account_id");
    if (accountId === null) return;
    sql.exec("DELETE FROM docs");
    sql.exec("DELETE FROM blobs");
    sql.exec("DELETE FROM devices");
    sql.exec("DELETE FROM meta");
    this.setMeta("account_id", accountId);
    this.setMeta("deleted", "1");
  }

  private async deleteAccount(device: DeviceRow): Promise<Response> {
    this.ctx.storage.transactionSync(() => this.clearAccountStorage());
    void device;
    await this.ctx.storage.setAlarm(Date.now());
    this.closeAllSockets("account_deleted");
    await this.deleteIdentitiesBestEffort();
    return jsonResponse({});
  }

  private getKey(): Response {
    const raw = this.getMeta("wrapped_key");
    if (raw === null) return jsonResponse({ wrapped: null });
    try {
      return jsonResponse({ wrapped: JSON.parse(raw) });
    } catch {
      return jsonResponse({ wrapped: null });
    }
  }

  private async putKey(request: Request): Promise<Response> {
    const contentLength = request.headers.get("content-length");
    if (contentLength !== null && Number(contentLength) > 16 * 1024) {
      return errorResponse(413, "quota", "The wrapped key is too large.");
    }
    const raw = await request.text();
    if (utf8ByteLength(raw) > 16 * 1024) {
      return errorResponse(413, "quota", "The wrapped key is too large.");
    }
    let payload: { wrapped?: unknown };
    try {
      payload = JSON.parse(raw) as { wrapped?: unknown };
    } catch {
      return errorResponse(400, "invalid_request", "Invalid request.");
    }
    if (
      payload === null ||
      typeof payload !== "object" ||
      !Object.prototype.hasOwnProperty.call(payload, "wrapped")
    ) {
      return errorResponse(400, "invalid_request", "Invalid request.");
    }
    const wrapped = validateWrappedKey(payload.wrapped);
    if (wrapped === undefined) {
      return errorResponse(400, "invalid_request", "Invalid wrapped key.");
    }
    if (wrapped === null) {
      this.setMeta("wrapped_key", null);
    } else {
      this.setMeta("wrapped_key", JSON.stringify(wrapped));
    }
    return jsonResponse({});
  }

  private listDevices(current: DeviceRow): Response {
    const rows = this.sql()
      .exec<DeviceRow & Record<string, SqlStorageValue>>(
        "SELECT id, token_hash, name, created_at, last_seen_at FROM devices ORDER BY created_at ASC, id ASC",
      )
      .toArray();
    return jsonResponse({
      devices: rows.map((row) => ({
        id: row.id,
        name: row.name,
        createdAt: row.created_at,
        lastSeenAt: row.last_seen_at,
        current: row.id === current.id,
      })),
    });
  }

  private deleteDevice(deviceId: string): Response {
    this.sql().exec("DELETE FROM devices WHERE id = ?", deviceId);
    this.closeSocketsForDevice(deviceId, "revoked");
    return jsonResponse({});
  }

  private getChanges(url: URL): Response {
    const sinceRaw = url.searchParams.get("since");
    const limitRaw = url.searchParams.get("limit");
    let since = 0;
    if (sinceRaw !== null) {
      if (!/^(0|[1-9][0-9]*)$/.test(sinceRaw)) {
        return errorResponse(400, "invalid_request", "Invalid since value.");
      }
      since = Number(sinceRaw);
      if (!Number.isSafeInteger(since)) {
        return errorResponse(400, "invalid_request", "Invalid since value.");
      }
    }
    let limit = 500;
    if (limitRaw !== null) {
      if (!/^(0|[1-9][0-9]*)$/.test(limitRaw)) {
        return errorResponse(400, "invalid_request", "Invalid limit value.");
      }
      const parsed = Number(limitRaw);
      if (!Number.isSafeInteger(parsed) || parsed < 1) {
        return errorResponse(400, "invalid_request", "Invalid limit value.");
      }
      limit = Math.min(parsed, 500);
    }

    const nowMs = Date.now();
    const result = this.ctx.storage.transactionSync(() => {
      const sql = this.sql();
      const cutoff = new Date(nowMs - TOMBSTONE_HORIZON_MS).toISOString();
      const maxRow = sql
        .exec<{ max_rev: number | null }>(
          "SELECT MAX(rev) AS max_rev FROM docs WHERE deleted = 1 AND updated_at < ?",
          cutoff,
        )
        .toArray()[0];
      const maxRev = maxRow?.max_rev ?? null;
      if (maxRev !== null) {
        sql.exec(
          "DELETE FROM docs WHERE deleted = 1 AND updated_at < ?",
          cutoff,
        );
        const previous = Number(this.getMeta("pruned_before_rev") ?? "0");
        if (maxRev > previous) {
          this.setMeta("pruned_before_rev", String(maxRev));
        }
      }
      const prunedBefore = Number(this.getMeta("pruned_before_rev") ?? "0");
      const reset = since > 0 && since < prunedBefore;
      const rows = sql
        .exec<DocRow & Record<string, SqlStorageValue>>(
          "SELECT id, kind, rev, deleted, blobs, body FROM docs WHERE rev > ? ORDER BY rev ASC LIMIT ?",
          since,
          limit + 1,
        )
        .toArray();
      const more = rows.length > limit;
      const page = more ? rows.slice(0, limit) : rows;
      const docs = page.map((row) => ({
        id: row.id,
        kind: row.kind,
        rev: row.rev,
        deleted: row.deleted === 1,
        blobs: parseBlobList(row.blobs),
        body: row.deleted === 1 ? null : row.body,
      }));
      const next = docs.length > 0 ? docs[docs.length - 1].rev : since;
      return { docs, next, more, reset };
    });
    return jsonResponse(result);
  }

  private async push(request: Request): Promise<Response> {
    const contentLength = request.headers.get("content-length");
    if (contentLength !== null && Number(contentLength) > MAX_BATCH_BYTES) {
      return errorResponse(413, "quota", "The batch is too large.");
    }
    const raw = await request.text();
    if (utf8ByteLength(raw) > MAX_BATCH_BYTES) {
      return errorResponse(413, "quota", "The batch is too large.");
    }
    let payload: unknown;
    try {
      payload = JSON.parse(raw);
    } catch {
      return errorResponse(400, "invalid_request", "Invalid request.");
    }
    if (
      payload === null ||
      typeof payload !== "object" ||
      !Array.isArray((payload as { docs?: unknown }).docs)
    ) {
      return errorResponse(400, "invalid_request", "Invalid request.");
    }
    const rawDocs = (payload as { docs: unknown[] }).docs;
    if (rawDocs.length > MAX_BATCH_DOCS) {
      return errorResponse(413, "quota", "The batch has too many documents.");
    }

    const docs: PushDoc[] = [];
    const seenIds = new Set<string>();
    for (const item of rawDocs) {
      if (item === null || typeof item !== "object" || Array.isArray(item)) {
        return errorResponse(400, "invalid_request", "Invalid document.");
      }
      const doc = item as Record<string, unknown>;
      if (typeof doc.id !== "string" || !isUuidV4(doc.id)) {
        return errorResponse(400, "invalid_request", "Invalid document id.");
      }
      if (seenIds.has(doc.id)) {
        return errorResponse(400, "invalid_request", "Duplicate document id.");
      }
      seenIds.add(doc.id);
      if (typeof doc.kind !== "string" || !VALID_KINDS.has(doc.kind)) {
        return errorResponse(400, "invalid_request", "Invalid document kind.");
      }
      if (
        typeof doc.baseRev !== "number" ||
        !Number.isSafeInteger(doc.baseRev) ||
        doc.baseRev < 0
      ) {
        return errorResponse(400, "invalid_request", "Invalid baseRev.");
      }
      if (typeof doc.deleted !== "boolean") {
        return errorResponse(400, "invalid_request", "Invalid deleted flag.");
      }
      if (
        !Array.isArray(doc.blobs) ||
        !doc.blobs.every((blob) => typeof blob === "string" && isBlobId(blob))
      ) {
        return errorResponse(400, "invalid_request", "Invalid blobs list.");
      }
      const blobs = doc.blobs as string[];
      let body: string | null = null;
      if (doc.deleted) {
        if (doc.body !== null && doc.body !== undefined) {
          return errorResponse(400, "invalid_request", "A tombstone has no body.");
        }
        if (blobs.length !== 0) {
          return errorResponse(400, "invalid_request", "A tombstone has no blobs.");
        }
      } else {
        if (typeof doc.body !== "string") {
          return errorResponse(400, "invalid_request", "Invalid document body.");
        }
        if (utf8ByteLength(doc.body) > MAX_DOC_BYTES) {
          return errorResponse(413, "quota", "A document is too large.");
        }
        body = doc.body;
      }
      docs.push({
        id: doc.id,
        kind: doc.kind,
        baseRev: doc.baseRev,
        deleted: doc.deleted,
        blobs,
        body,
      });
    }

    const nowMs = Date.now();
    const now = stamp();
    let nextRev = 0;

    const outcome = this.ctx.storage.transactionSync((): PushOutcome => {
      const sql = this.sql();
      if (this.getMeta("deleted") === "1") {
        return {
          error: errorResponse(
            410,
            "account_deleted",
            "Your cloud account was deleted.",
          ),
        };
      }

      const day = utcDay(nowMs);
      let pushDay = this.getMeta("push_day");
      let pushCount = Number(this.getMeta("push_count") ?? "0");
      if (pushDay !== day) {
        pushDay = day;
        pushCount = 0;
      }
      if (pushCount >= MAX_PUSHES_PER_DAY) {
        return {
          error: errorResponse(
            429,
            "rate_limited",
            "Sync paused until tomorrow.",
          ),
        };
      }

      // Missing blob check.
      const referenced = new Set<string>();
      for (const doc of docs) {
        if (!doc.deleted) {
          for (const blob of doc.blobs) referenced.add(blob);
        }
      }
      const missing: string[] = [];
      for (const blobId of referenced) {
        const found = sql
          .exec("SELECT id FROM blobs WHERE id = ?", blobId)
          .toArray();
        if (found.length === 0) missing.push(blobId);
      }
      if (missing.length > 0) {
        return {
          error: errorResponse(
            422,
            "missing_blob",
            "Upload the referenced blobs first.",
            { blobs: missing },
          ),
        };
      }

      // Read current docs for conflict detection and refcount diffs.
      const current = new Map<string, DocRow | null>();
      const conflicts: Array<Record<string, unknown>> = [];
      for (const doc of docs) {
        const rows = sql
          .exec<DocRow & Record<string, SqlStorageValue>>(
            "SELECT id, kind, rev, deleted, blobs, body FROM docs WHERE id = ?",
            doc.id,
          )
          .toArray();
        const row = rows.length > 0 ? rows[0] : null;
        current.set(doc.id, row);
        const currentRev = row ? row.rev : 0;
        const matches =
          doc.baseRev === currentRev ||
          (doc.baseRev === 0 && (row === null || row.deleted === 1));
        if (!matches && row) {
          conflicts.push({
            id: row.id,
            kind: row.kind,
            rev: row.rev,
            deleted: row.deleted === 1,
            blobs: parseBlobList(row.blobs),
            body: row.deleted === 1 ? null : row.body,
          });
        } else if (!matches) {
          // Unreachable: a missing row only conflicts for baseRev != 0, which
          // cannot happen since currentRev is 0.
          conflicts.push({ id: doc.id, kind: doc.kind, rev: 0, deleted: false, blobs: [], body: null });
        }
      }
      if (conflicts.length > 0) {
        return {
          error: errorResponse(409, "conflict", "Conflict.", { conflicts }),
        };
      }

      // Document count quota.
      const liveRow = sql
        .exec<{ n: number }>("SELECT COUNT(*) AS n FROM docs WHERE deleted = 0")
        .toArray()[0];
      let liveCount = liveRow?.n ?? 0;
      for (const doc of docs) {
        const row = current.get(doc.id) ?? null;
        const oldLive = row !== null && row.deleted !== 1;
        const newLive = !doc.deleted;
        if (oldLive !== newLive) liveCount += newLive ? 1 : -1;
      }
      if (liveCount > MAX_DOCS) {
        return {
          error: errorResponse(413, "quota", "Cloud storage is full."),
        };
      }

      let rev = Number(this.getMeta("rev") ?? "0");
      const revs: Record<string, number> = {};
      for (const doc of docs) {
        const row = current.get(doc.id) ?? null;
        const oldBlobs =
          row && row.deleted !== 1 ? parseBlobList(row.blobs) : [];
        const newBlobs = doc.deleted ? [] : doc.blobs;
        const oldSet = new Set(oldBlobs);
        const newSet = new Set(newBlobs);

        for (const blobId of oldSet) {
          if (newSet.has(blobId)) continue;
          const refRow = sql
            .exec<{ refs: number }>(
              "SELECT refs FROM blobs WHERE id = ?",
              blobId,
            )
            .toArray()[0];
          if (!refRow) continue;
          const refs = refRow.refs - 1;
          if (refs <= 0) {
            sql.exec(
              "UPDATE blobs SET refs = 0, created_at = ? WHERE id = ?",
              now,
              blobId,
            );
          } else {
            sql.exec(
              "UPDATE blobs SET refs = ? WHERE id = ?",
              refs,
              blobId,
            );
          }
        }
        for (const blobId of newSet) {
          if (oldSet.has(blobId)) continue;
          const refRow = sql
            .exec<{ refs: number }>(
              "SELECT refs FROM blobs WHERE id = ?",
              blobId,
            )
            .toArray()[0];
          if (!refRow) continue;
          if (refRow.refs === 0) {
            sql.exec(
              "UPDATE blobs SET refs = 1, created_at = ? WHERE id = ?",
              now,
              blobId,
            );
          } else {
            sql.exec(
              "UPDATE blobs SET refs = ? WHERE id = ?",
              refRow.refs + 1,
              blobId,
            );
          }
        }

        rev += 1;
        revs[doc.id] = rev;
        sql.exec(
          `INSERT INTO docs (id, kind, rev, deleted, blobs, body, updated_at)
           VALUES (?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(id) DO UPDATE SET
             kind = excluded.kind,
             rev = excluded.rev,
             deleted = excluded.deleted,
             blobs = excluded.blobs,
             body = excluded.body,
             updated_at = excluded.updated_at`,
          doc.id,
          doc.kind,
          rev,
          doc.deleted ? 1 : 0,
          JSON.stringify(doc.deleted ? [] : doc.blobs),
          doc.deleted ? null : doc.body,
          now,
        );
      }

      this.setMeta("rev", String(rev));
      this.setMeta("push_day", pushDay);
      this.setMeta("push_count", String(pushCount + 1));
      nextRev = rev;
      return { revs };
    });

    if ("error" in outcome) return outcome.error;

    await this.scheduleNextAlarm();
    this.broadcastRev(nextRev);
    return jsonResponse({ revs: outcome.revs, next: nextRev });
  }

  private async putBlob(request: Request, blobId: string): Promise<Response> {
    if (!isBlobId(blobId)) {
      return errorResponse(400, "invalid_request", "Invalid blob id.");
    }
    const contentLength = request.headers.get("content-length");
    if (contentLength !== null && Number(contentLength) > MAX_BLOB_BYTES) {
      return errorResponse(413, "quota", "The blob is too large.");
    }
    const bytes = await request.arrayBuffer();
    if (bytes.byteLength > MAX_BLOB_BYTES) {
      return errorResponse(413, "quota", "The blob is too large.");
    }
    const accountId = this.getMeta("account_id");
    if (!accountId) {
      return errorResponse(500, "internal", "Something went wrong.");
    }
    const key = `acct/${accountId}/${blobId}`;
    const existing = this.sql()
      .exec("SELECT id FROM blobs WHERE id = ?", blobId)
      .toArray();
    if (existing.length > 0) {
      // Idempotent upload: overwrite the same bytes, refs/quota unchanged.
      try {
        await this.env.BLOBS.put(key, bytes, {
          httpMetadata: { contentType: "application/octet-stream" },
        });
      } catch {
        return errorResponse(500, "internal", "Could not store the blob.");
      }
      return jsonResponse({});
    }

    const now = stamp();
    const reserved = this.ctx.storage.transactionSync(() => {
      const sql = this.sql();
      const total = Number(this.getMeta("blob_bytes") ?? "0");
      if (total + bytes.byteLength > MAX_TOTAL_BLOB_BYTES) return false;
      sql.exec(
        "INSERT INTO blobs (id, size, refs, created_at) VALUES (?, ?, 0, ?)",
        blobId,
        bytes.byteLength,
        now,
      );
      this.setMeta("blob_bytes", String(total + bytes.byteLength));
      return true;
    });
    if (!reserved) {
      return errorResponse(413, "quota", "Cloud storage is full.");
    }
    try {
      await this.env.BLOBS.put(key, bytes, {
        httpMetadata: { contentType: "application/octet-stream" },
      });
    } catch {
      this.ctx.storage.transactionSync(() => {
        const sql = this.sql();
        const row = sql
          .exec<{ size: number }>("SELECT size FROM blobs WHERE id = ?", blobId)
          .toArray()[0];
        if (row) {
          const total = Math.max(0, Number(this.getMeta("blob_bytes") ?? "0") - row.size);
          sql.exec("DELETE FROM blobs WHERE id = ?", blobId);
          this.setMeta("blob_bytes", String(total));
        }
      });
      return errorResponse(500, "internal", "Could not store the blob.");
    }
    await this.scheduleNextAlarm();
    return jsonResponse({});
  }

  private async headBlob(blobId: string): Promise<Response> {
    if (!isBlobId(blobId)) return new Response(null, { status: 404 });
    const accountId = this.getMeta("account_id");
    if (!accountId) return new Response(null, { status: 404 });
    const object = await this.env.BLOBS.head(`acct/${accountId}/${blobId}`);
    if (!object) return new Response(null, { status: 404 });
    return new Response(null, {
      status: 200,
      headers: {
        "content-type": "application/octet-stream",
        "content-length": String(object.size),
        etag: object.httpEtag,
      },
    });
  }

  private async getBlob(blobId: string): Promise<Response> {
    if (!isBlobId(blobId)) {
      return errorResponse(404, "not_found", "Blob not found.");
    }
    const accountId = this.getMeta("account_id");
    if (!accountId) {
      return errorResponse(404, "not_found", "Blob not found.");
    }
    const object = await this.env.BLOBS.get(`acct/${accountId}/${blobId}`);
    if (!object || !("body" in object)) {
      return errorResponse(404, "not_found", "Blob not found.");
    }
    return new Response(object.body, {
      status: 200,
      headers: {
        "content-type": "application/octet-stream",
        "content-length": String(object.size),
        etag: object.httpEtag,
      },
    });
  }

  private openLive(request: Request, device: DeviceRow): Response {
    if (request.headers.get("upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "upgrade_required", "WebSocket upgrade required.");
    }
    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ deviceId: device.id });
    return new Response(null, { status: 101, webSocket: client });
  }

  private broadcastRev(next: number): void {
    const message = JSON.stringify({ next });
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.send(message);
      } catch {
        // Closed sockets are ignored; the runtime drops them from getWebSockets.
      }
    }
  }

  private closeSocketsForDevice(deviceId: string, reason: string): void {
    for (const ws of this.ctx.getWebSockets()) {
      let attachment: { deviceId?: string } | null = null;
      try {
        attachment = ws.deserializeAttachment() as { deviceId?: string } | null;
      } catch {
        attachment = null;
      }
      if (attachment?.deviceId === deviceId) {
        try {
          ws.close(1008, reason);
        } catch {
          // Already closed.
        }
      }
    }
  }

  private closeAllSockets(reason: string): void {
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(1008, reason);
      } catch {
        // Already closed.
      }
    }
  }

  async webSocketMessage(
    _ws: WebSocket,
    _message: string | ArrayBuffer,
  ): Promise<void> {
    // Clients do not send application messages on /v1/live.
  }

  async webSocketClose(
    ws: WebSocket,
    code: number,
    reason: string,
    _wasClean: boolean,
  ): Promise<void> {
    if (
      code >= 1000 &&
      code < 5000 &&
      ![1004, 1005, 1006, 1015].includes(code)
    ) {
      ws.close(code, reason);
    } else {
      ws.close();
    }
  }

  async webSocketError(ws: WebSocket, _error: unknown): Promise<void> {
    try {
      ws.close(1011, "error");
    } catch {
      // Already closed.
    }
  }

  private async deleteIdentitiesBestEffort(): Promise<number> {
    const rows = this.sql()
      .exec<{ id_key: string }>("SELECT id_key FROM identities")
      .toArray();
    let remaining = 0;
    for (const row of rows) {
      try {
        const stub = this.env.IDENTITY.get(
          this.env.IDENTITY.idFromName(row.id_key),
        );
        const response = await stub.fetch("https://identity.internal/delete", {
          method: "POST",
        });
        if (!response.ok) {
          remaining += 1;
          continue;
        }
        this.sql().exec("DELETE FROM identities WHERE id_key = ?", row.id_key);
      } catch {
        remaining += 1;
      }
    }
    return remaining;
  }

  private async scheduleNextAlarm(): Promise<void> {
    const row = this.sql()
      .exec<{ min_created: string | null }>(
        "SELECT MIN(created_at) AS min_created FROM blobs WHERE refs = 0",
      )
      .toArray()[0];
    const minCreated = row?.min_created ?? null;
    let due: number | null = null;
    if (minCreated !== null) {
      const parsed = Date.parse(minCreated);
      due = Number.isFinite(parsed) ? parsed + BLOB_GC_MS : Date.now();
    }
    const lastActiveRaw = this.getMeta("last_active_at");
    if (lastActiveRaw !== null) {
      const last = Date.parse(lastActiveRaw);
      if (Number.isFinite(last)) {
        const inactiveDue = last + ACCOUNT_INACTIVITY_MS;
        if (due === null || inactiveDue < due) due = inactiveDue;
      }
    }
    if (due === null) {
      const current = await this.ctx.storage.getAlarm();
      if (current !== null) await this.ctx.storage.deleteAlarm();
      return;
    }
    const existing = await this.ctx.storage.getAlarm();
    if (existing !== due) {
      await this.ctx.storage.setAlarm(due);
    }
  }

  async alarm(): Promise<void> {
    return this.serial.run(() => this.handleAlarm());
  }

  private async handleAlarm(): Promise<void> {
    this.ensureSchema();
    const accountId = this.getMeta("account_id");
    let deleted = this.getMeta("deleted") === "1";
    if (!deleted && accountId !== null) {
      const lastActiveRaw = this.getMeta("last_active_at");
      const last = lastActiveRaw === null ? Number.NaN : Date.parse(lastActiveRaw);
      if (
        Number.isFinite(last) &&
        Date.now() - last >= ACCOUNT_INACTIVITY_MS
      ) {
        this.ctx.storage.transactionSync(() => this.clearAccountStorage());
        deleted = true;
      }
    }
    if (deleted) {
      if (!accountId) {
        await this.ctx.storage.deleteAll();
        this.schemaReady = false;
        return;
      }
      try {
        const remaining = await this.deleteIdentitiesBestEffort();
        if (remaining > 0) {
          await this.ctx.storage.setAlarm(Date.now() + 60_000);
          return;
        }
        const prefix = `acct/${accountId}/`;
        let batches = 0;
        while (true) {
          const listed = await this.env.BLOBS.list({ prefix, limit: 1000 });
          if (listed.objects.length === 0) break;
          const keys = listed.objects.map((object) => object.key);
          await this.env.BLOBS.delete(keys);
          batches += 1;
          if (batches >= 20) {
            await this.ctx.storage.setAlarm(Date.now() + 1_000);
            return;
          }
        }
        await this.ctx.storage.deleteAll();
        this.schemaReady = false;
        return;
      } catch {
        try {
          await this.ctx.storage.setAlarm(Date.now() + 60_000);
        } catch {
          // If the object is already gone there is nothing left to clean.
        }
        return;
      }
    }

    if (!accountId) return;
    const cutoff = new Date(Date.now() - BLOB_GC_MS).toISOString();
    const due = this.sql()
      .exec<{ id: string; size: number } & Record<string, SqlStorageValue>>(
        "SELECT id, size FROM blobs WHERE refs = 0 AND created_at <= ? LIMIT 500",
        cutoff,
      )
      .toArray();
    if (due.length > 0) {
      const keys = due.map((row) => `acct/${accountId}/${row.id}`);
      try {
        await this.env.BLOBS.delete(keys);
      } catch {
        try {
          await this.ctx.storage.setAlarm(Date.now() + 60_000);
        } catch {
          // Alarm will retry from the runtime on the next failure.
        }
        return;
      }
      this.ctx.storage.transactionSync(() => {
        const sql = this.sql();
        let total = Number(this.getMeta("blob_bytes") ?? "0");
        for (const row of due) {
          const current = sql
            .exec<{ refs: number }>(
              "SELECT refs FROM blobs WHERE id = ?",
              row.id,
            )
            .toArray()[0];
          if (!current || current.refs !== 0) continue;
          sql.exec("DELETE FROM blobs WHERE id = ?", row.id);
          total = Math.max(0, total - row.size);
        }
        this.setMeta("blob_bytes", String(total));
      });
    }
    await this.scheduleNextAlarm();
  }
}
