// Named masking rules. A random value is replaced only by a label that says
// where it came from, and wherever the harness can check the value instead of
// hiding it (a password hash, a sealed document, a QR code, a PKCE verifier),
// it checks it and puts the result in the label. README.md lists what each
// rule can still hide.
import { createDecipheriv, createHash, createHmac } from "node:crypto";
import { argon2id, parsePhc, verifyPhc } from "./argon2.ts";
import { table, textOf, type DbCell, type DbSnapshot, type DbTable } from "./db.ts";
import { decodeQrPath } from "./qr.ts";

const UUID_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/g;
const TOKEN43_RE = /(?<![A-Za-z0-9_-])[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])/g;
const HEX64_RE = /(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])/g;
const QR_PATH_RE = /(<path d=")(M\d+ \d+h1v1h-1z[^"]*)(")/g;

/** Columns that hold the SHA-256 of a random secret. */
const HASH_COLUMNS: Record<string, string> = {
  sessions: "token_hash",
  sync_devices: "token_hash",
  group_invites: "token_hash",
  email_tokens: "token_hash",
  sync_pair_codes: "code_hash",
};

export const sha256 = (value: string | Buffer) => createHash("sha256").update(value).digest("hex");
const b64url = (value: Buffer) => value.toString("base64url");
const escapeRegex = (value: string) => value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

const wrappingKeys = new Map<string, Buffer>();

/** Two seconds of work each, and asked again for every reading of a step. */
function wrappingKey(passphrase: string, salt: Buffer, { m, t, p }: { m: number; t: number; p: number }): Buffer {
  const id = JSON.stringify([passphrase, salt.toString("hex"), m, t, p]);
  const key = wrappingKeys.get(id) ?? argon2id(Buffer.from(passphrase), salt, m, t, p, 32);
  wrappingKeys.set(id, key);
  return key;
}

export interface MaskedSnapshot {
  tables: Record<string, { columns: string[]; rows: Record<string, any>[] }>;
  schema: Record<string, string>;
  pragmas: Record<string, string>;
}

/** AES-256-GCM as crypto.rs seals: nonce, ciphertext, tag. */
function open(key: Buffer, sealed: Buffer, aad: string): Buffer | null {
  if (sealed.length < 28 || key.length !== 32) return null;
  try {
    const decipher = createDecipheriv("aes-256-gcm", key, sealed.subarray(0, 12));
    decipher.setAAD(Buffer.from(aad));
    decipher.setAuthTag(sealed.subarray(sealed.length - 16));
    return Buffer.concat([decipher.update(sealed.subarray(12, sealed.length - 16)), decipher.final()]);
  } catch {
    return null;
  }
}

/** Decodes canonical, padded base64 only. */
function strictBase64(text: string): Buffer | null {
  const bytes = Buffer.from(text, "base64");
  return bytes.toString("base64") === text ? bytes : null;
}

export class Masker {
  counts: Record<string, number> = {};
  /** Random raw value -> label. */
  private values = new Map<string, string>();
  /** SHA-256 of a random secret -> label. */
  private hashes = new Map<string, string>();
  /** Primary key -> label. */
  private ids = new Map<string, string>();
  private nextLabel = new Map<string, number>();
  private usedLabels = new Map<string, string>();
  private shortCodes = new Set<string>();
  /** Every password and passphrase a step sent, newest last. */
  private passwords: string[] = [];
  /** Every form value a step sent: such a value is no secret to mask. */
  private sent = new Set<string>();
  private libraryKeys: Buffer[] = [];
  /** Those of them no scenario typed in. */
  private randomKeys: Buffer[] = [];
  /** Salts and nonces seen, to report one that repeats. */
  private fresh = new Map<string, string>();
  private seedHashes = new Map<string, string>();
  private seedMigrations = new Set<string>();

  constructor(manifest: any, seed?: DbSnapshot) {
    for (const user of Object.values<any>(manifest?.users ?? {})) this.passwords.push(user.password);
    const devices = manifest?.devices ?? {};
    if (devices.phoneToken) this.secret(devices.phoneToken, "<token:alice phone>");
    if (devices.laptopToken) this.secret(devices.laptopToken, "<token:alice laptop>");
    if (manifest?.invites?.carol) this.secret(manifest.invites.carol, "<token:invite carol>");
    for (const [name, value] of Object.entries<any>(manifest?.sessions ?? {})) this.secret(value, `<token:session ${name}>`);
    if (seed) {
      const users = table(seed, "users");
      for (const row of users?.rows ?? []) {
        const hash = textOf(row.values[users!.columns.indexOf("password_hash")]);
        const name = textOf(row.values[users!.columns.indexOf("username")]);
        if (hash) this.seedHashes.set(hash, `<password hash of the fixture:${name}>`);
      }
      for (const row of table(seed, "_sqlx_migrations")?.rows ?? []) this.seedMigrations.add(JSON.stringify(row.values));
    }
  }

  clone(): Masker {
    const copy = new Masker(null);
    copy.counts = { ...this.counts };
    copy.values = new Map(this.values);
    copy.hashes = new Map(this.hashes);
    copy.ids = new Map(this.ids);
    copy.nextLabel = new Map(this.nextLabel);
    copy.usedLabels = new Map(this.usedLabels);
    copy.shortCodes = new Set(this.shortCodes);
    copy.passwords = [...this.passwords];
    copy.sent = new Set(this.sent);
    copy.libraryKeys = [...this.libraryKeys];
    copy.randomKeys = [...this.randomKeys];
    copy.fresh = new Map(this.fresh);
    copy.seedHashes = this.seedHashes;
    copy.seedMigrations = this.seedMigrations;
    return copy;
  }

  private count(rule: string) {
    this.counts[rule] = (this.counts[rule] ?? 0) + 1;
  }

  /** The label, made unique: two different values never share one. */
  private unique(label: string, raw: string): string {
    let candidate = label;
    for (let n = 2; (this.usedLabels.get(candidate) ?? raw) !== raw; n += 1) candidate = label.replace(/>$/, `~${n}>`);
    this.usedLabels.set(candidate, raw);
    return candidate;
  }

  private numbered(kind: string, raw: string): string {
    const n = (this.nextLabel.get(kind) ?? 0) + 1;
    this.nextLabel.set(kind, n);
    return this.unique(`<${kind}#${n}>`, raw);
  }

  private secret(raw: string, label: string) {
    this.values.set(raw, label);
    this.hashes.set(sha256(raw), label);
    this.usedLabels.set(label, raw);
  }

  /** A value a scenario read from an answer or a mail. Its label comes from
   * the database row that holds it when there is one. */
  registerCapture(raw: string, fallback: string) {
    if (!raw || this.values.has(raw) || this.ids.has(raw)) return;
    const label = this.hashes.get(sha256(raw)) ?? this.unique(fallback, raw);
    this.values.set(raw, label);
    this.hashes.set(sha256(raw), label);
    if (raw.length < 8) this.shortCodes.add(raw);
    // The video debugger shows a run by the first group of its id.
    if (/^[0-9a-f]{8}-[0-9a-f]{4}-/.test(raw)) {
      this.values.set(raw.slice(0, 8), label.replace(/>$/, ", first 8>"));
      this.shortCodes.add(raw.slice(0, 8));
    }
  }

  /** Notes the form or JSON fields a step sends. */
  registerSent(fields: Record<string, unknown>) {
    for (const [name, value] of Object.entries(fields)) {
      if (typeof value !== "string" || !value) continue;
      this.sent.add(value);
      if (/pass/i.test(name) && !this.passwords.includes(value)) this.passwords.push(value);
    }
  }

  /** Random values and passwords that must never reach a log. */
  secrets(): Map<string, string> {
    const out = new Map<string, string>();
    for (const [raw, label] of this.values) {
      if (raw.length >= 32 && !/^[0-9a-f-]{36}$/.test(raw) && !label.startsWith("<cloud blob")) out.set(raw, label);
    }
    for (const password of this.passwords) if (password.length >= 8) out.set(password, "a password or passphrase");
    for (const key of this.libraryKeys) {
      out.set(key.toString("base64"), "the cloud library key");
      out.set(b64url(key), "the cloud library key");
    }
    return out;
  }

  registerSnapshot(snapshot: DbSnapshot) {
    for (const t of snapshot.tables) {
      const at = t.columns.indexOf("id");
      if (at < 0 || t.name === "sync_blobs") continue;
      for (const row of t.rows) this.registerId(textOf(row.values[at]), t.name);
    }
    // sync_docs also keeps documents whose row is gone.
    const docs = table(snapshot, "sync_docs");
    if (docs) {
      const at = docs.columns.indexOf("doc_id");
      for (const row of syncDocOrder(docs)) this.registerId(textOf(row.values[at]), "sync_docs");
    }
    for (const [name, column] of Object.entries(HASH_COLUMNS)) {
      const t = table(snapshot, name);
      const at = t?.columns.indexOf(column) ?? -1;
      for (const row of at < 0 ? [] : t!.rows) {
        const hash = textOf(row.values[at]);
        if (hash && /^[0-9a-f]{64}$/.test(hash) && !this.hashes.has(hash)) this.hashes.set(hash, this.numbered(`secret in ${name}`, hash));
      }
    }
    const links = table(snapshot, "cloud_links");
    if (links) {
      const [keyAt, userAt] = [links.columns.indexOf("library_key"), links.columns.indexOf("user_id")];
      for (const row of links.rows) {
        const text = textOf(row.values[keyAt]);
        const key = text ? strictBase64(text) : null;
        if (!key || key.length !== 32 || this.libraryKeys.some((k) => k.equals(key))) continue;
        this.libraryKeys.push(key);
        // A key the scenario typed in is compared as it is.
        if (this.sent.has(`rrkey:1:${b64url(key)}`)) continue;
        const owner = this.ids.get(textOf(row.values[userAt]) ?? "") ?? "?";
        this.values.set(text!, this.unique(`<library key of ${owner}>`, text!));
        this.values.set(b64url(key), this.unique(`<library key, url form, of ${owner}>`, b64url(key)));
        this.randomKeys.push(key);
      }
    }
    // The cloud names a photo by an HMAC under the library key.
    for (const key of this.randomKeys) {
      for (const t of snapshot.tables) {
        for (const row of t.rows) {
          for (const value of row.values) {
            if (value === null || typeof value !== "object" || !("blob" in value) || !value.blob.startsWith("/9j/")) continue;
            const photo = Buffer.from(value.blob, "base64");
            const id = createHmac("sha256", key).update(photo).digest("hex");
            if (!this.values.has(id)) this.values.set(id, `<cloud blob id of ${sha256(photo).slice(0, 12)}>`);
          }
        }
      }
    }
  }

  private registerId(raw: string | undefined, kind: string) {
    if (raw && !this.ids.has(raw)) this.ids.set(raw, this.values.get(raw) ?? this.numbered(/^.{14}4.{4}[89ab]/.test(raw) || !/^[0-9a-f-]{36}$/.test(raw) ? `${kind}.id` : `${kind}.id, NOT A VERSION 4 UUID`, raw));
  }

  private once(value: Buffer, what: string, where: string): string {
    const key = `${what}:${value.toString("hex")}`;
    const before = this.fresh.get(key);
    if (before !== undefined && before !== where) return `${what} REUSED`;
    this.fresh.set(key, where);
    return `${value.length}-byte ${what}`;
  }

  private passwordHash(text: string): string {
    const seed = this.seedHashes.get(text);
    if (seed) {
      this.count("password_hash.seed");
      return seed;
    }
    const parsed = parsePhc(text);
    if (!parsed) return text;
    this.count("password_hash.verified");
    const owner = [...this.passwords].reverse().find((password) => verifyPhc(text, password));
    const salt = this.once(parsed.salt, "salt", text);
    return `<password hash ${parsed.params}, ${salt}, ${parsed.hash.length}-byte hash, ` +
      (owner === undefined ? `MATCHES NO PASSWORD ${sha256(text).slice(0, 8)}>` : `verifies ${JSON.stringify(owner)}>`);
  }

  private normalizeCell(name: string, column: string, value: DbCell): any {
    if (value === null || typeof value !== "string") return value;
    if (name === "users" && column === "password_hash") return this.passwordHash(value);
    return this.maskText(value);
  }

  maskSnapshot(snapshot: DbSnapshot): MaskedSnapshot {
    const tables: MaskedSnapshot["tables"] = {};
    for (const t of snapshot.tables) {
      // sync_docs: the Blood triggers delete and insert where Rust updates in
      // place, so a row's place in the file differs while its seq does not.
      const ordered = t.name === "sync_docs" ? syncDocOrder(t) : t.rows;
      const rows = ordered.map((row) => {
        const out: Record<string, any> = t.name === "sync_docs" ? {} : { "(rowid)": row.rowid };
        t.columns.forEach((column, i) => {
          out[column] = this.normalizeCell(t.name, column, row.values[i]);
        });
        if (t.name === "_sqlx_migrations" && !this.seedMigrations.has(JSON.stringify(row.values))) {
          const time = row.values[t.columns.indexOf("execution_time")] as any;
          if (time && "int" in time && !time.int.startsWith("-")) {
            this.count("migration.execution_time");
            out.execution_time = "<integer>";
          }
        }
        return out;
      });
      tables[t.name] = { columns: t.columns, rows };
    }
    return { tables, schema: snapshot.schema, pragmas: snapshot.pragmas };
  }

  /** Replaces a random QR code by what it says. A code without a random
   * value is left alone and compared module by module. */
  maskQr(text: string): { text: string; replaced: boolean } {
    let replaced = false;
    const out = text.replace(QR_PATH_RE, (all, before: string, path: string, after: string) => {
      let says: string;
      try {
        const qr = decodeQrPath(path);
        const masked = this.maskText(qr.text);
        if (masked === qr.text) return all;
        says = `version ${qr.version} level ${qr.level} says ${masked}`;
      } catch (error) {
        says = `BROKEN (${(error as Error).message}) ${sha256(path).slice(0, 8)}`;
      }
      replaced = true;
      this.count("qr.decoded");
      return `${before}<qr ${says}>${after}`;
    });
    return { text: out, replaced };
  }

  /** The progress of a video run. The speech, on-screen text and photo lanes
   * run side by side, so events are compared lane by lane, in order within
   * each; `elapsedMs` is real time and only has to be a number that never
   * goes down. */
  maskProgress(text: string): string {
    let value: any;
    try {
      value = JSON.parse(text);
    } catch {
      return text;
    }
    // Written back, it must be the same text: spacing and key order count.
    if (!Array.isArray(value?.events) || JSON.stringify(value) !== text) return text;
    this.count("media.progress");
    let last = 0;
    const lanes = new Map<string, any[]>();
    for (const event of value.events) {
      const lane = event.phase ?? { audio: "audio", download: "download", description: "description", "ocr-plan": "ocr", ocr: "ocr" }[event.kind as string] ?? (event.kind === "status" ? "status" : "end");
      if ("elapsedMs" in event) {
        const ok = Number.isInteger(event.elapsedMs) && event.elapsedMs >= last;
        if (ok) last = event.elapsedMs;
        event.elapsedMs = ok ? "<ms>" : `NOT A RISING NUMBER: ${JSON.stringify(event.elapsedMs)}`;
      }
      lanes.set(lane, [...(lanes.get(lane) ?? []), event]);
    }
    value.events = Object.fromEntries([...lanes].sort(([a], [b]) => (a < b ? -1 : 1)));
    return JSON.stringify(value, null, 1);
  }

  /** The Claude token request: the verifier must be the one whose challenge
   * the sign-in page showed. */
  maskVerifier(text: string): string {
    return text.replace(/("code_verifier":")([^"]*)(")/g, (_all, before: string, verifier: string, after: string) => {
      const challenge = this.values.get(b64url(createHash("sha256").update(verifier).digest()));
      this.count("claude.code_verifier");
      return `${before}<verifier of ${challenge ?? `NO KNOWN CHALLENGE ${sha256(verifier).slice(0, 8)}`}, ${verifier.length} characters>${after}`;
    });
  }

  /** PUT /v1/key: opens the wrapped key with the passphrases sent so far. */
  maskWrappedKey(text: string): string {
    let wrapped: any;
    try {
      wrapped = JSON.parse(text).wrapped;
    } catch {}
    if (!wrapped || typeof wrapped !== "object") return text;
    const [salt, nonce, ct] = ["salt", "nonce", "ct"].map((name) => strictBase64(String(wrapped[name] ?? "")));
    let verdict = "MALFORMED";
    if (salt && nonce && ct && wrapped.p === 1 && wrapped.m <= 65536 && wrapped.t <= 4) {
      verdict = "OPENS WITH NO PASSPHRASE SENT";
      for (const passphrase of [...this.passwords].reverse()) {
        const kek = wrappingKey(passphrase, salt, wrapped);
        const key = open(kek, Buffer.concat([nonce, ct]), "recipe-repository-key-v1");
        if (key) {
          verdict = `opens with ${JSON.stringify(passphrase)} to ${this.maskText(b64url(key))}`;
          break;
        }
      }
    }
    this.count("cloud.wrapped_key");
    const labels: Record<string, string> = {
      salt: salt ? this.once(salt, "salt", wrapped.ct) : "?",
      nonce: nonce ? this.once(nonce, "nonce", wrapped.ct) : "?",
      ct: `${ct?.length ?? "?"} bytes, ${verdict}`,
    };
    return text.replace(/"(salt|nonce|ct)":"[^"]*"/g, (_all, name: string) => `"${name}":"<${labels[name]}>"`);
  }

  /** POST /v1/push to the cloud: opens every document body. */
  maskSealedDocs(text: string): string {
    let docs: any[];
    try {
      docs = JSON.parse(text).docs;
    } catch {
      return text;
    }
    let out = text;
    for (const doc of Array.isArray(docs) ? docs : []) {
      if (typeof doc?.body !== "string") continue;
      const sealed = strictBase64(doc.body);
      const plain = sealed && this.openAny(sealed, `${doc.id}|${doc.kind}`);
      this.count("cloud.sealed_document");
      out = out.replace(JSON.stringify(doc.body), () =>
        plain
          ? `<sealed, ${this.once(sealed!.subarray(0, 12), "nonce", doc.body)}: ${plain.toString("utf8")}>`
          : `<SEALED BODY DOES NOT OPEN ${sha256(doc.body).slice(0, 8)}>`);
    }
    return out;
  }

  /** PUT /v1/blobs/{id} to the cloud: opens the photo and checks its id. */
  maskSealedBlob(id: string, body: Buffer): string {
    const plain = this.openAny(body, id);
    this.count("cloud.sealed_blob");
    if (!plain) return `<SEALED BLOB DOES NOT OPEN ${sha256(body).slice(0, 8)}>`;
    const right = this.libraryKeys.some((key) => createHmac("sha256", key).update(plain).digest("hex") === id);
    return `<sealed photo, ${this.once(body.subarray(0, 12), "nonce", sha256(body))}, sha256 ${sha256(plain)}${right ? "" : ", WRONG ID"}>`;
  }

  private openAny(sealed: Buffer, aad: string): Buffer | null {
    for (const key of this.libraryKeys) {
      const plain = open(key, sealed, aad);
      if (plain) return plain;
    }
    return null;
  }

  maskText(text: string): string {
    if (!text) return text;
    let out = text;
    // Longer values first, so one that contains another wins.
    for (const [raw, label] of [...this.values].sort((a, b) => b[0].length - a[0].length)) {
      if (this.shortCodes.has(raw) || !out.includes(raw)) continue;
      const parts = out.split(raw);
      for (let i = 1; i < parts.length; i += 1) this.count("secret.known");
      out = parts.join(label);
    }
    out = out.replace(UUID_RE, (raw) => {
      const label = this.ids.get(raw);
      this.count(label ? "id.db" : "uuid.unbound");
      return label ?? `<uuid:${sha256(raw).slice(0, 12)}>`;
    });
    out = out.replace(TOKEN43_RE, (raw) => {
      const label = this.hashes.get(sha256(raw));
      this.count(label ? "secret.db_hash" : "token.unbound");
      return label ?? `<token:${sha256(raw).slice(0, 12)}>`;
    });
    out = out.replace(HEX64_RE, (raw) => {
      const label = this.hashes.get(raw);
      if (!label) return raw;
      this.count("secret.db_hash");
      return `<sha256 of ${label}>`;
    });
    for (const raw of this.shortCodes) {
      out = out.replace(new RegExp(`(?<![0-9A-Za-z])${escapeRegex(raw)}(?![0-9A-Za-z])`, "g"), () => {
        this.count("secret.short");
        return this.values.get(raw)!;
      });
    }
    return out;
  }
}

function syncDocOrder(t: DbTable) {
  const [seq, id] = [t.columns.indexOf("seq"), t.columns.indexOf("doc_id")];
  const key = (row: { values: DbCell[] }) => BigInt((row.values[seq] as any)?.int ?? -1);
  return [...t.rows].sort((a, b) => {
    const [x, y] = [key(a), key(b)];
    return x < y ? -1 : x > y ? 1 : String(a.values[id]).localeCompare(String(b.values[id]));
  });
}
