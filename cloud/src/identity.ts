import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env.ts";
import {
  ADDRESS_CODE_LIMIT,
  RATE_WINDOW_MS,
  Serial,
  jsonResponse,
} from "./util.ts";

const SCHEMA = `
CREATE TABLE IF NOT EXISTS state (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  account_id TEXT,
  code_hash TEXT,
  code_expires_at INTEGER,
  tries INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS sends (
  ts INTEGER NOT NULL
);
`;

export interface IdentityStartRequest {
  codeHash: string;
  expiresAt: number;
  now: number;
}

export interface IdentityStartResult {
  sent: boolean;
}

export interface IdentityVerifyRequest {
  codeHash: string;
  now: number;
  newAccountId: string;
}

export interface IdentityVerifyResult {
  ok: boolean;
  accountId?: string;
  isNew?: boolean;
}

/**
 * One object per email HMAC. Stores the pending code hash, attempt count,
 * per-address send timestamps and (after first verification) the account id.
 * The raw email address never reaches this object.
 */
export class Identity extends DurableObject<Env> {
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
    if (request.method !== "POST") {
      return jsonResponse({ error: "not_found" }, 404);
    }

    if (url.pathname === "/start") {
      const body = (await request.json().catch(() => null)) as
        | IdentityStartRequest
        | null;
      if (
        !body ||
        typeof body.codeHash !== "string" ||
        typeof body.expiresAt !== "number" ||
        typeof body.now !== "number"
      ) {
        return jsonResponse({ error: "bad_request" }, 400);
      }
      const result: IdentityStartResult = {
        sent: this.start(body.codeHash, body.expiresAt, body.now),
      };
      return jsonResponse(result);
    }

    if (url.pathname === "/verify") {
      const body = (await request.json().catch(() => null)) as
        | IdentityVerifyRequest
        | null;
      if (
        !body ||
        typeof body.codeHash !== "string" ||
        typeof body.now !== "number" ||
        typeof body.newAccountId !== "string"
      ) {
        return jsonResponse({ error: "bad_request" }, 400);
      }
      const result = this.verify(body.codeHash, body.now, body.newAccountId);
      return jsonResponse(result);
    }

    if (url.pathname === "/delete") {
      await this.ctx.storage.deleteAll();
      this.schemaReady = false;
      return jsonResponse({ ok: true });
    }

    return jsonResponse({ error: "not_found" }, 404);
  }

  private start(codeHash: string, expiresAt: number, now: number): boolean {
    return this.ctx.storage.transactionSync(() => {
      const sql = this.ctx.storage.sql;
      sql.exec("DELETE FROM sends WHERE ts <= ?", now - RATE_WINDOW_MS);
      const row = sql.exec("SELECT COUNT(*) AS n FROM sends").toArray()[0] as
        | { n: number }
        | undefined;
      if ((row?.n ?? 0) >= ADDRESS_CODE_LIMIT) return false;
      sql.exec("INSERT INTO sends (ts) VALUES (?)", now);
      sql.exec(
        "INSERT INTO state (id, tries) VALUES (1, 0) ON CONFLICT(id) DO NOTHING",
      );
      sql.exec(
        "UPDATE state SET code_hash = ?, code_expires_at = ?, tries = 0 WHERE id = 1",
        codeHash,
        expiresAt,
      );
      return true;
    });
  }

  private verify(
    codeHash: string,
    now: number,
    newAccountId: string,
  ): IdentityVerifyResult {
    return this.ctx.storage.transactionSync(() => {
      const sql = this.ctx.storage.sql;
      const row = sql
        .exec(
          "SELECT account_id, code_hash, code_expires_at, tries FROM state WHERE id = 1",
        )
        .toArray()[0] as
        | {
            account_id: string | null;
            code_hash: string | null;
            code_expires_at: number | null;
            tries: number;
          }
        | undefined;
      if (!row || !row.code_hash) return { ok: false };

      if (
        row.code_expires_at === null ||
        now >= row.code_expires_at ||
        row.tries >= 5
      ) {
        sql.exec(
          "UPDATE state SET code_hash = NULL, code_expires_at = NULL, tries = 0 WHERE id = 1",
        );
        return { ok: false };
      }

      if (row.code_hash !== codeHash) {
        const tries = row.tries + 1;
        if (tries >= 5) {
          sql.exec(
            "UPDATE state SET code_hash = NULL, code_expires_at = NULL, tries = 0 WHERE id = 1",
          );
        } else {
          sql.exec("UPDATE state SET tries = ? WHERE id = 1", tries);
        }
        return { ok: false };
      }

      let accountId = row.account_id;
      let isNew = false;
      if (!accountId) {
        accountId = newAccountId;
        isNew = true;
      }
      sql.exec(
        "UPDATE state SET account_id = ?, code_hash = NULL, code_expires_at = NULL, tries = 0 WHERE id = 1",
        accountId,
      );
      return { ok: true, accountId, isNew };
    });
  }
}
