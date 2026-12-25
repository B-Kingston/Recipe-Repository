// Scenario engine. It starts both sides on their own copy of the fixture,
// sends each step to both, waits until neither has work left, and compares
// the answer, the whole database and every request the servers made.
import path from "node:path";
import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import { CookieJar, formEncode, multipartBody, rawExchange, request, type HttpResponse } from "./http-client.ts";
import { HERE, Lab, REPO_ROOT, SEED_DB, loadManifest, sleep, type Side } from "./lab.ts";
import { Masker, sha256, type MaskedSnapshot } from "./mask.ts";
import { checkpointCopy, readDbFiles, readSnapshot, sameFiles, snapshotOf, writeDbFiles, type DbFiles, type DbSnapshot } from "./db.ts";
import { matchRoute, parseSourceRoutes, type RouteDef } from "./routes-src.ts";
import { PlantProxy, type PlantRule } from "./plant-proxy.ts";
import { Migration33 } from "./allow.ts";
import { clip, dbDiff, headerDiff, indent, normalizeHtml, same, stubDiff, textDiff, type StubEntry } from "./diff.ts";
import type { HarnessOptions, RawStep, RequestStep, Scenario, Step } from "./types.ts";

/** How long the slower side may take to reach the same state. */
const SETTLE_MS = 5000;
const POLL_MS = 25;
const SIDES = ["a", "b"] as const;
/** Written by background work that a partial port may not have yet. */
const BACKGROUND_TABLES = ["recipe_embeddings"];
/** Routes that only work when another one ran in the same process. */
const NEEDS_MEMORY: [RegExp, RegExp][] = [
  [/authorise-codex\/(status|check)/, /^GET \/settings\/authorise-codex$/],
  [/^POST \/settings\/authorise-claude$/, /^GET \/settings\/authorise-claude$/],
  [/^POST \/settings\/cloud\/(verify|unlock|key|new-key)$/, /^POST \/settings\/cloud\/(start|verify)$/],
  [/^GET \/ai\/import\//, /^POST \/ai\/generate$/],
  [/^GET \/settings\/media-debug\/\{/, /^POST \/settings\/media-debug$/],
];

class StepFailure extends Error {
  detail: string;
  raw: Record<string, string | Buffer>;
  constructor(message: string, detail = "", raw: Record<string, string | Buffer> = {}) {
    super(message);
    this.detail = detail;
    this.raw = raw;
  }
}

interface SideRun {
  side: Side;
  host: string;
  port: number;
  masker: Masker;
  jars: Map<string, CookieJar>;
  vars: Map<string, string>;
  /** Stub entries already compared. */
  stubSeen: number;
  files?: DbFiles;
  snapshot?: DbSnapshot;
  /** Everything the server printed in earlier starts. */
  log: string;
  /** Routes run in this process, for NEEDS_MEMORY. */
  ran: Set<string>;
}

interface Reading {
  files: DbFiles;
  stubs: any[];
}

interface View {
  masker: Masker;
  response?: Normal;
  db: MaskedSnapshot;
  stubs: StubEntry[];
}

interface Normal {
  status: number;
  statusLine: string;
  headers: [string, string][];
  body: string;
  problems: string[];
}

const pair = async <T>(work: (side: Side) => Promise<T>): Promise<Record<Side, T>> => {
  const [a, b] = await Promise.all(SIDES.map(work));
  return { a, b };
};

function headerValues(headers: [string, string][], name: string): string[] {
  return headers.filter(([key]) => key.toLowerCase() === name).map(([, value]) => value);
}

function isText(type: string): boolean {
  return type === "" || /^text\/|json|javascript|xml|x-www-form-urlencoded/.test(type.toLowerCase());
}

function bodyText(bytes: Buffer, type: string, looksText = false): string | null {
  if (!isText(type) && !looksText) return null;
  const text = bytes.toString("utf8");
  return Buffer.from(text, "utf8").equals(bytes) ? text : null;
}

const describeBytes = (bytes: Buffer) => `(${bytes.length} bytes, sha256 ${sha256(bytes)})`;

/** Content-Length is compared as "right for this body" when there is a body,
 * because masked values may differ in length, and as a number when not. */
function lengthHeader(value: string, body: Buffer): string {
  return body.length > 0 && value === String(body.length) ? "(the body's length)" : value;
}

/** HTTP reason phrases and header name case/order are representation details:
 * this compares the status code and every header name in lower case, sorted by
 * name (repeated headers keep their relative order). Upstream `pkg/http`
 * writes its own case and order; see README.md. */
function compareStatusLine(line: string): string {
  const m = /^(HTTP\/\d\.\d) (\d{3})/.exec(line);
  return m ? `${m[1]} ${m[2]}` : line;
}

function compareHeaders(headers: [string, string][]): [string, string][] {
  return headers
    .map(([name, value], i) => ({ name: name.toLowerCase(), value, i }))
    .sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : a.i - b.i))
    .map((h): [string, string] => [h.name, h.value]);
}

function normalizeResponse(response: HttpResponse, masker: Masker, step?: RequestStep): Normal {
  const type = headerValues(response.headers, "content-type")[0] ?? "";
  const isHtml = /^text\/html\b/i.test(type);
  const text = bodyText(response.body, type);
  let body: string;
  if (text === null) body = describeBytes(response.body);
  else {
    const masked = masker.maskText(masker.maskQr(type.startsWith("application/json") ? masker.maskProgress(text) : text).text);
    body = isHtml ? normalizeHtml(masked) : masked;
  }
  // A HEAD page's Content-Length describes the unnormalised HTML bytes, which
  // legitimately differ when one side uses named entities and the other
  // decimal ones; each side still computes it from its own output.
  const headHtml = (step?.method ?? "GET").toUpperCase() === "HEAD" && isHtml;
  return {
    status: response.status,
    statusLine: `${response.version} ${response.status} ${response.reason}`,
    headers: response.headers.map(([name, value]) => {
      if (name.toLowerCase() !== "content-length") return [name, masker.maskText(value)];
      if (headHtml && /^\d+$/.test(value)) return [name, "(the page's length)"];
      return [name, lengthHeader(value, response.body)];
    }),
    body,
    problems: response.problems,
  };
}

/** Like `compareHeaders`, for the exact bytes compared by a raw step: normalises
 * each HTTP response head (HTTP minor version, status reason, header name case and
 * order, and the `Connection` header, whose meaning the connection-close marker
 * keeps) and keeps the bodies. Accepted difference A; see README.md. */
function normalizeRawResponses(data: Buffer): string {
  const text = data.toString("latin1");
  const out: string[] = [];
  let at = 0;
  const chunkedEnd = (from: number): number => {
    let p = from;
    while (p < text.length) {
      const eol = text.indexOf("\r\n", p);
      if (eol < 0) return text.length;
      const size = Number.parseInt(text.slice(p, eol).split(";")[0].trim(), 16);
      if (!Number.isFinite(size) || size < 0) return text.length;
      p = eol + 2 + size + 2;
      if (size === 0) {
        const blank = text.indexOf("\r\n\r\n", eol + 2);
        return blank < 0 ? Math.min(text.length, eol + 4) : blank + 4;
      }
    }
    return text.length;
  };
  while (at < text.length) {
    if (!text.startsWith("HTTP/", at)) {
      out.push(text.slice(at));
      break;
    }
    const headEnd = text.indexOf("\r\n\r\n", at);
    if (headEnd < 0) {
      out.push(text.slice(at));
      break;
    }
    const lines = text.slice(at, headEnd).split("\r\n");
    const status = lines[0].replace(/^HTTP\/\d\.\d (\d{3}).*$/, "$1");
    const headers: [string, string][] = [];
    for (const line of lines.slice(1)) {
      const colon = line.indexOf(":");
      if (colon <= 0) continue;
      const name = line.slice(0, colon).toLowerCase();
      if (name === "connection") continue;
      headers.push([name, line.slice(colon + 1).trim()]);
    }
    const bodyStart = headEnd + 4;
    const statusCode = Number(status);
    // Accepted difference A: Rust answers Expect: 100-continue with an interim
    // 100 response, Blood starts with the final answer.
    if (statusCode >= 100 && statusCode < 200) {
      at = bodyStart;
      continue;
    }
    const header = (name: string) => headers.filter(([k]) => k === name).map(([, v]) => v);
    let body = "";
    if (statusCode === 204 || statusCode === 304) {
      at = bodyStart;
    } else if (header("transfer-encoding").some((v) => /\bchunked\b/i.test(v))) {
      const bodyEnd = chunkedEnd(bodyStart);
      body = text.slice(bodyStart, bodyEnd);
      at = bodyEnd;
    } else if (header("content-length")[0] !== undefined && /^\d+$/.test(header("content-length")[0]!)) {
      const n = Number(header("content-length")[0]);
      if (n === 0 || text.startsWith("HTTP/", bodyStart)) {
        at = bodyStart;
      } else {
        const bodyEnd = Math.min(text.length, bodyStart + n);
        body = text.slice(bodyStart, bodyEnd);
        at = bodyEnd;
      }
    } else {
      body = text.slice(bodyStart);
      at = text.length;
    }
    let shownHeaders = headers;
    let shownBody = body;
    // Accepted difference A: a malformed request gets an empty 400 from Rust
    // and Blood's 400 "Bad Request" body.
    if (statusCode === 400 && (body === "" || /^Bad Request\n?$/.test(body))) {
      shownBody = "";
      shownHeaders = headers
        .filter(([name, value]) => !(name === "content-type" && value.startsWith("text/plain")))
        .map(([name, value]) => name === "content-length" ? [name, "0"] : [name, value]);
    }
    const canon = compareHeaders(shownHeaders).map(([n, v]) => `${n}: ${v}`).join("\r\n");
    out.push(`${status}\r\n${canon}\r\n\r\n${shownBody}`);
  }
  return out.join("");
}

function stableJson(value: unknown): string {
  if (Array.isArray(value)) return "[" + value.map(stableJson).join(",") + "]";
  if (value !== null && typeof value === "object") {
    const obj = value as Record<string, unknown>;
    return "{" + Object.keys(obj).sort().map((key) => JSON.stringify(key) + ":" + stableJson(obj[key])).join(",") + "}";
  }
  return JSON.stringify(value);
}

/** One request to a stub. Header names are compared without case and across
 * names without order, neither of which means anything to a receiver; the
 * order of repeated headers is kept. */
function normalizeStub(entry: any, masker: Masker): StubEntry {
  const raw = Buffer.from(entry.body, "base64");
  const type = headerValues(entry.headers, "content-type")[0] ?? "";
  let body: string;
  const blob = entry.server === "http:8083" && entry.method === "PUT" ? /^\/v1\/blobs\/([0-9a-f]{64})$/.exec(entry.url) : null;
  if (blob) body = masker.maskSealedBlob(blob[1], raw);
  else {
    let text = bodyText(raw, type, /^\s*[{[]/.test(raw.subarray(0, 8).toString("latin1")));
    if (text !== null) {
      if (entry.server === "http:8083" && entry.method === "PUT" && entry.url === "/v1/key") text = masker.maskWrappedKey(text);
      if (entry.server === "http:8083" && entry.method === "POST" && entry.url === "/v1/push") text = masker.maskSealedDocs(text);
      if (text.includes('"code_verifier":"')) text = masker.maskVerifier(text);
    }
    body = text === null ? describeBytes(raw) : masker.maskText(text);
  }
  const providerPost = entry.method === "POST" && (entry.server === "http:8081" ||
    (entry.server === "https:443" && (entry.url === "/v1/responses" || entry.url === "/v1/messages")));
  if (providerPost) {
    // Accepted difference (README): a provider client may stream or not and its
    // JSON field order is immaterial; compare the canonical request without
    // stream hints.
    try {
      const parsed = JSON.parse(raw.toString("utf8")) as Record<string, unknown>;
      delete parsed.stream;
      delete parsed.stream_options;
      // Accepted difference (README): Blood caps Anthropic non-streaming
      // max_tokens at 21,332; Rust sends 32,000. Other values still differ.
      if (parsed.max_tokens === 21332 || parsed.max_tokens === 32000) {
        parsed.max_tokens = "<accepted Anthropic non-streaming max_tokens>";
      }
      body = masker.maskText(stableJson(parsed));
    } catch {
      // Keep the existing body for non-JSON requests.
    }
  }
  const headers = (entry.headers as [string, string][])
    .map(([name, value]): [string, string] => {
      const key = name.toLowerCase();
      return [key, key === "content-length" ? lengthHeader(value, raw) : masker.maskText(value)];
    })
    // Accepted difference (README): Blood's HTTP client adds its default User-Agent and
    // Connection: close to embedding requests; reqwest sends neither.
    .filter(([key]) => !(entry.server === "http:8080" && (key === "user-agent" || key === "connection")))
    // Accepted difference (README): a provider client's transport headers are immaterial.
    .filter(([key]) => !(entry.server === "http:8081" && key !== "authorization" && key !== "content-type" && key !== "host"))
    .filter(([key]) => !(entry.server === "https:443" && (key === "accept-encoding" || key === "accept-language" || key === "connection" || key === "sec-fetch-mode" || key === "user-agent")))
    .sort((x, y) => (x[0] < y[0] ? -1 : x[0] > y[0] ? 1 : 0));
  return { server: entry.server, method: entry.method, url: masker.maskText(entry.url), headers, body };
}

function fill(template: string, vars: Map<string, string>): string {
  return template.replace(/\{\{([^}]+)\}\}/g, (_all, name: string) => {
    const value = vars.get(name);
    if (value === undefined) throw new StepFailure(`the scenario uses {{${name}}} before a step captured it`);
    return value;
  });
}

function fillJson(value: any, vars: Map<string, string>): any {
  if (typeof value === "string") return fill(value, vars);
  if (Array.isArray(value)) return value.map((item) => fillJson(item, vars));
  if (value && typeof value === "object") return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, fillJson(item, vars)]));
  return value;
}

/** Requests must match one after another within one stub, but which stub was
 * asked first is a race between background tasks. */
const byServer = (entries: StubEntry[]) => [...entries].sort((a, b) => (a.server < b.server ? -1 : a.server > b.server ? 1 : 0));

function samplePathOf(pattern: string): string {
  if (pattern.endsWith("/{*rest}")) return pattern.replace("/{*rest}", "/app.css");
  return pattern.replace(/\{([^}]+)\}/g, (_all, name: string) => {
    if (name === "version" || name === "url_index" || name === "idx" || name === "seconds") return "0";
    if (name === "direction") return "down";
    if (name === "provider") return "codex";
    if (name === "file") return "0.jpg";
    if (name === "token" || name === "run_id" || name === "flow_id" || name === "message_id" || name === "note_id" || name === "block_id" || name === "id") {
      return "00000000-0000-4000-8000-000000000000";
    }
    return "missing";
  });
}

function describeStep(step: Step): string {
  if (step.op === undefined || step.op === "request") return `${step.method ?? "GET"} ${step.path}${step.as && step.as !== "__none" ? ` as ${step.as}` : ""}`;
  if (step.op === "raw") return `raw connection: ${step.name}`;
  if (step.op === "waitDb") return `wait for ${step.sql}`;
  if (step.op === "waitPage") return `wait for ${step.contains} on ${step.path}`;
  if (step.op === "waitStub") return `wait for a stub request with ${step.contains}`;
  if (step.op === "stubExtract") return `read ${step.save} from a stub request`;
  return [step.op, (step as any).now, (step as any).server].filter(Boolean).join(" ");
}

class ScenarioRun {
  runs = {} as Record<Side, SideRun>;
  proxy?: PlantProxy;
  hitRoutes = new Set<string>();
  notes: string[] = [];
  skipped: string[] = [];
  /** Partial mode: B's state is older than A's. */
  private behind = false;
  /** Partial mode: A has work under way that a restart would lose. */
  private pending = false;
  private dir: string;
  private safeId: string;
  private plant?: PlantRule;
  private lab: Lab;
  private scenario: Scenario;
  private h: Harness;

  constructor(h: Harness, scenario: Scenario, plant?: PlantRule) {
    this.plant = plant;
    this.h = h;
    this.lab = h.lab;
    this.scenario = scenario;
    this.safeId = scenario.id.replace(/[^\w.-]/g, "_");
    this.dir = path.join(this.lab.root, this.safeId);
  }

  private image = (side: Side) => this.h.options[side];
  private dbFile = (side: Side) => path.join(this.dir, side, "recipes.sqlite3");

  async start() {
    const { options, seed, manifest } = this.h;
    await pair((side) => this.lab.resetStub(side));
    // A new install creates its schema, 0033 included; an older database is
    // upgraded before Blood gets it.
    await pair(async (side) => {
      const ip = await this.lab.startServer(side, this.image(side), path.join(this.dir, side), `${this.safeId}`, {
        fresh: this.scenario.fresh,
        env: this.scenario.env,
        anyAnswer: side === "b" && !!options.ported,
        prepare: this.scenario.fresh ? undefined : (dbFile) => {
          if (this.scenario.seedSql) this.applySql(dbFile, this.scenario.seedSql);
          if (side === "b") this.h.migration33?.apply(dbFile, "2026-12-24 11:59:00");
        },
      });
      this.runs[side] = {
        side,
        host: ip,
        port: 3000,
        masker: new Masker(manifest, this.scenario.fresh ? undefined : seed),
        jars: new Map(),
        vars: new Map(),
        stubSeen: 0,
        log: "",
        ran: new Set(),
      };
    });
    if (this.plant) {
      this.proxy = new PlantProxy({ targetHost: this.runs.b.host, targetPort: 3000, plants: [this.plant], scenario: this.scenario.id, dbFile: this.dbFile("b"), lab: this.lab });
      await this.proxy.start();
      this.runs.b.host = "127.0.0.1";
      this.runs.b.port = this.proxy.port;
    }
    if (options.ported) {
      await this.quietA();
      this.behind = true;
    } else if (!this.scenario.dropped) await this.compare("after both servers started");
  }

  private applySql(dbFile: string, statements: string[]) {
    const db = new DatabaseSync(dbFile);
    try {
      for (const sql of statements) db.exec(sql);
      db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
    } finally {
      db.close();
    }
  }

  private usesPorted(step: RequestStep): boolean {
    return this.h.options.ported!.includes(this.keyOf(step));
  }

  async run() {
    if (this.scenario.dropped) {
      await this.runDropped();
      return;
    }
    const { ported } = this.h.options;
    for (let i = 0; i < this.scenario.steps.length; i += 1) {
      const step = this.scenario.steps[i];
      if (ported && !this.scenario.steps.slice(i).some((later) => (later.op ?? "request") === "request" && this.usesPorted(later as RequestStep))) return;
      const where = `step ${i + 1} of ${this.scenario.steps.length}, ${describeStep(step)}`;
      try {
        await this.step(step, where, i);
      } catch (error) {
        if (error instanceof StepFailure) {
          error.message = `${where}: ${error.message}`;
          throw error;
        }
        throw new StepFailure(`${where}: ${(error as Error).message ?? error}`);
      }
      this.h.steps += 1;
    }
  }

  /** Blood-only audit for a dropped scenario: login and open the main pages,
   * request every dropped route and every route this scenario used to cover,
   * follow internal links and assert no 5xx, dead link, mail recovery or cloud
   * sync UI. */
  private async runDropped() {
    const banned = ["Cloud sync", "/settings/cloud", "Forgot password", "/forgot", "Recovery email", "/settings/email"];
    const pageBodies: { actor: string; path: string; body: string }[] = [];
    const fail = (message: string, detail = "") => { throw new StepFailure(`dropped sanity: ${message}`, detail); };
    const send = async (actor: string, method: string, path: string, opts: Partial<RequestStep> = {}) => {
      const step: RequestStep = { as: actor, method, path, ...opts };
      const run = this.runs.b;
      const built = this.build(step, run);
      let res: HttpResponse;
      try {
        res = await request(run.host, run.port, built.target, { method: built.method, headers: built.headers, body: built.body, timeoutMs: 20_000 });
      } catch (error) {
        fail(`${actor} ${method} ${path} gave no answer: ${(error as Error).message}`, this.logTails("b"));
      }
      if (actor !== "__none") run.jars.get(actor)!.ingest(res!.headers);
      const key = this.routeOf(built.method, built.target)?.key;
      if (key) this.recordHit(key, this.scenario.id, res!.status, false);
      return res!;
    };
    const sane = (res: HttpResponse, what: string, allowed?: number[]) => {
      if (res.status >= 500 || res.problems.length > 0) fail(`${what} answered ${res.status} ${res.problems.join("; ")}`, clip(res.body.toString("utf8"), 800));
      if (allowed && !allowed.includes(res.status)) fail(`${what} answered ${res.status}, expected ${allowed.join("/")}`, clip(res.body.toString("utf8"), 800));
      return res;
    };
    const inspect = (res: HttpResponse, actor: string, path: string, checkBanned: boolean) => {
      if (res.status !== 200) return;
      const body = res.body.toString("utf8");
      if (checkBanned) for (const token of banned) {
        if (body.includes(token)) fail(`${actor}'s ${path} offers dropped mail/cloud feature (${token})`, clip(body, 1200));
      }
      pageBodies.push({ actor, path, body });
    };
    // Sign in the three fixture accounts so authenticated pages can be checked.
    const users: any = this.h.manifest.users;
    for (const name of ["alice", "bob", "carol"]) {
      const user = users[name];
      const res = await send(name, "POST", "/login", { form: { username: name, password: user.password, next: "/" } });
      sane(res, `login ${name}`, [303]);
    }
    const pages: [string, string, number[]][] = [
      ["guest", "/login", [200]],
      ["guest", "/healthz", [200]],
      ["guest", "/healthz/backup", [200]],
      ["guest", "/display.css", [200]],
      ["guest", "/forgot", [404, 200]],
      ["guest", "/settings/email", [303, 404]],
      ["guest", "/reset/not-a-token", [200]],
      ["guest", "/email/verify/not-a-token", [200]],
    ];
    for (const actor of ["alice", "bob", "carol"]) {
      pages.push(
        [actor, "/", [200]],
        [actor, "/settings", [200]],
        [actor, "/settings/library-data", [200]],
        [actor, "/onboarding", [200]],
        [actor, "/settings/password", [200]],
        [actor, "/settings/delete-account", [200]],
        [actor, "/accounts/new", [200]],
        [actor, "/settings/email", [404]],
      );
    }
    for (const [actor, path, allowed] of pages) {
      const res = sane(await send(actor, "GET", path), `${actor} GET ${path}`, allowed);
      inspect(res, actor, path, true);
      if (path === "/healthz" && res.body.toString("utf8") !== "ok") fail("/healthz is not exactly ok", clip(res.body.toString("utf8"), 200));
      if (path === "/reset/not-a-token" || path === "/email/verify/not-a-token") {
        const body = res.body.toString("utf8");
        if (!body.toLowerCase().includes("expired")) fail(`${path} is not the expired page`, clip(body, 800));
        if (body.includes('name="new_password"') || body.includes("/email/verify/not-a-token")) fail(`${path} still offers recovery controls`, clip(body, 1200));
      }
      if (path === "/settings/email" && actor !== "guest" && !res.body.toString("utf8").includes("Not found")) {
        // 404 is the expected sensible page for the dropped recovery email page.
      }
    }
    // Every dropped cloud route must fail cleanly (never 5xx) and show no cloud UI.
    for (const route of this.h.sourceRoutes.filter((r) => r.path.startsWith("/settings/cloud/"))) {
      const path = samplePathOf(route.path);
      const opts: Partial<RequestStep> = route.method === "POST" ? { form: {} } : {};
      const res = sane(await send("alice", route.method, path, opts), `alice ${route.method} ${path}`);
      inspect(res, "alice", path, true);
    }
    // Internal links on every inspected page: no dropped links, no dead routes.
    const skipped = /^(\/static\/|\/display\.css$|\/healthz(?:\/backup)?$|#|https?:|mailto:|javascript:|data:)/i;
    for (const { actor, path, body } of pageBodies) {
      for (const match of body.matchAll(/\b(href|action)\s*=\s*"([^"]*)"/g)) {
        const kind = match[1];
        const raw = match[2].replaceAll("&amp;", "&");
        if (!raw.startsWith("/") || skipped.test(raw)) continue;
        const target = raw.split("#")[0].split("?")[0];
        for (const prefix of ["/settings/cloud", "/forgot", "/settings/email"]) {
          if (target === prefix || target.startsWith(`${prefix}/`)) fail(`${actor}'s ${path} links to dropped ${target} (${kind})`);
        }
        if (["/static/", "/display.css", "/healthz", "/healthz/backup"].some((p) => target.startsWith(p))) continue;
        const methods = kind === "href" ? ["GET", "HEAD"] : ["GET", "POST", "PUT", "DELETE"];
        if (!methods.some((method) => matchRoute(this.h.sourceRoutes, method, target))) {
          fail(`${actor}'s ${path} has a dead ${kind} ${target}`);
        }
      }
    }
    // Every route this scenario used to request is still answered by Blood (never 5xx).
    for (const key of this.scenario.routes) {
      const route = this.h.sourceRoutes.find((r) => r.key === key);
      if (!route) continue;
      const path = samplePathOf(route.path);
      const opts: Partial<RequestStep> = route.method === "POST" || route.method === "PUT"
        ? (path.startsWith("/v1/") ? { json: {} } : { form: {} })
        : {};
      const res = sane(await send("guest", route.method, path, opts), `guest ${route.method} ${path}`);
      inspect(res, "guest", path, false);
    }
    // Directly hitting the dropped mail endpoints is safe and never shows recovery forms.
    for (const [method, path] of [["GET", "/forgot"], ["POST", "/forgot"], ["GET", "/settings/email"], ["POST", "/settings/email"]] as [string, string][]) {
      const res = sane(await send("alice", method, path, method === "POST" ? { form: {} } : {}), `alice ${method} ${path}`);
      if (res.status === 200 && !res.body.toString("utf8").includes("Not found")) {
        fail(`alice ${method} ${path} still serves a recovery page`);
      }
    }
    this.notes.push(`dropped audit: pages, links and ${this.scenario.routes.length} routes checked on Blood`);
  }

  private routeOf(method: string, target: string): RouteDef | undefined {
    return matchRoute(this.h.sourceRoutes, method, target);
  }

  private async step(step: Step, where: string, index: number) {
    const { ported } = this.h.options;
    switch (step.op) {
      case "sleep":
        return sleep(step.ms);
      case "hold":
      case "release":
        if (step.op === "hold") this.pending = !!ported;
        await pair((side) => this.lab.stubControl(side, step.op, { server: step.server }));
        return;
      case "stubSet":
        await pair((side) => this.lab.stubControl(side, "set", step.set));
        return;
      case "clock":
        for (const side of SIDES) this.lab.setClock(side, step.now);
        return;
      case "restart":
        this.pending = false;
        await pair((side) => this.restart(side, step.now));
        if (ported) {
          await this.quietA();
          this.behind = true;
          return;
        }
        return this.compare(where);
      case "stubExtract":
        await this.each((side) => this.waitFor(step.timeoutMs ?? 5000, `side ${side.toUpperCase()} sent no request that matches ${step.regex}`, async () => {
          const run = this.runs[side];
          for (const entry of (await this.lab.stubLog(side)).reverse()) {
            if (step.server && entry.server !== step.server) continue;
            const raw = Buffer.from(entry.body, "base64").toString("utf8");
            const match = new RegExp(step.regex, step.flags ?? "").exec(`${raw}\n${entry.url}`);
            if (!match) continue;
            const value = match[step.group ?? 1] ?? match[0];
            run.vars.set(step.save, value);
            run.masker.registerCapture(value, step.label);
            return true;
          }
          return false;
        }));
        return;
      case "waitStub":
        await this.each((side) => this.waitFor(step.timeoutMs ?? 10_000, `side ${side.toUpperCase()} sent fewer than ${step.min ?? 1} requests with ${step.contains}`, async () => {
          const found = (await this.lab.stubLog(side)).filter((entry) =>
            (!step.server || entry.server === step.server) &&
            (entry.url.includes(step.contains) || Buffer.from(entry.body, "base64").toString("utf8").includes(step.contains)));
          return found.length >= (step.min ?? 1);
        }));
        return;
      case "waitDb":
        await this.each((side) => this.waitFor(step.timeoutMs ?? 10_000, `side ${side.toUpperCase()}'s database never got there`, async () => {
          const copy = path.join(this.dir, `wait-${side}.sqlite3`);
          writeDbFiles(await readDbFiles(this.dbFile(side)), copy);
          const db = new DatabaseSync(copy);
          try {
            const row: any = db.prepare(fill(step.sql, this.runs[side].vars)).get();
            return Number(row ? Object.values(row)[0] : 0) >= (step.min ?? 1);
          } finally {
            db.close();
          }
        }));
        // Both are done with that work, so both must have done the same.
        if (!ported) return this.compare(where);
        this.pending = false;
        if (this.behind) return;
        return this.compare(where);
      case "waitPage":
        await this.each((side) => this.waitFor(step.timeoutMs ?? 60_000, `side ${side.toUpperCase()}'s ${step.path} never showed ${JSON.stringify(step.contains)}`, async () => {
          const run = this.runs[side];
          const { target, headers } = this.build({ as: step.as, path: step.path }, run);
          return (await request(run.host, run.port, target, { headers })).body.includes(step.contains);
        }));
        if (!ported) return this.compare(where);
        return;
      case "raw":
        if (ported) return;
        return this.raw(step, where);
      default:
        return this.request(step, where, index);
    }
  }

  private async each(work: (side: Side) => Promise<void>) {
    if (this.h.options.ported && this.behind) return work("a");
    await pair(work);
  }

  private async waitFor(ms: number, failure: string, check: () => Promise<boolean>) {
    const deadline = Date.now() + ms;
    while (!(await check())) {
      if (Date.now() > deadline) throw new StepFailure(`${failure} within ${ms} ms`, this.logTails());
      await sleep(40);
    }
  }

  private async restart(side: Side, now?: string) {
    const run = this.runs[side];
    const left = await this.lab.stopServer(side);
    run.log += left?.log ?? "";
    const ip = await this.lab.startServer(side, this.image(side), path.join(this.dir, side), this.safeId, {
      keep: true,
      now,
      env: this.scenario.env,
      anyAnswer: side === "b" && !!this.h.options.ported,
    });
    run.ran.clear();
    if (side === "b" && this.proxy) this.proxy.targetHost = ip;
    else run.host = ip;
  }

  /** Waits until side A alone has no work left (partial mode). */
  private async quietA() {
    let before: Reading | undefined;
    const deadline = Date.now() + SETTLE_MS;
    while (Date.now() < deadline) {
      const now = await this.read("a");
      if (before && sameFiles(before.files, now.files) && before.stubs.length === now.stubs.length) break;
      before = now;
      await sleep(60);
    }
    const run = this.runs.a;
    run.files = before!.files;
    run.snapshot = snapshotOf(before!.files, path.join(this.dir, "read-a.sqlite3"));
    run.masker.registerSnapshot(run.snapshot);
  }

  /** Partial mode: puts B where A is. Both start again on the same database,
   * because a server also does work when it starts (files recipes in folders,
   * fails answers left pending); restarting B alone would show that as a
   * difference. A keeps running only while a later step needs its memory. */
  private async catchUp(index: number) {
    if (!this.behind) return;
    await this.quietA();
    const again = (side: Side) => this.lab.startServer(side, this.image(side), path.join(this.dir, side), this.safeId, { keep: true, env: this.scenario.env, anyAnswer: side === "b" });
    const a = this.runs.a;
    a.stubSeen = (await this.lab.stubLog("a")).length;
    const stubState = await this.lab.stubControl("a", "export");
    const restartA = !this.needsMemoryFrom(index);
    await pair(async (side) => {
      if (side === "a" && !restartA) return;
      this.runs[side].log += (await this.lab.stopServer(side))?.log ?? "";
    });
    if (restartA) a.files = await readDbFiles(this.dbFile("a"));
    writeDbFiles(a.files!, this.dbFile("b"));
    checkpointCopy(this.dbFile("b"));
    this.h.migration33?.apply(this.dbFile("b"), "2026-12-24 11:59:00");
    await this.lab.stubControl("b", "import", stubState);
    const [hostA, hostB] = await Promise.all([restartA ? again("a") : a.host, again("b")]);
    a.host = hostA;
    if (restartA) a.ran.clear();
    await this.quietA();
    this.runs.b = {
      ...this.runs.b,
      host: hostB,
      masker: a.masker.clone(),
      jars: new Map([...a.jars].map(([name, jar]) => [name, jar.clone()])),
      vars: new Map(a.vars),
      ran: new Set(),
    };
    this.behind = false;
    for (const side of SIDES) this.runs[side].stubSeen = (await this.lab.stubLog(side)).length;
  }

  private needsMemoryFrom(index: number): boolean {
    return this.scenario.steps.slice(index).some((step) => {
      if (step.op === "waitPage") return true;
      if (step.op !== undefined && step.op !== "request") return false;
      const key = this.keyOf(step);
      return NEEDS_MEMORY.some(([route, maker]) => route.test(key) && [...this.runs.a.ran].some((ran) => maker.test(ran)));
    });
  }

  private keyOf(step: RequestStep): string {
    const method = (step.method ?? "GET").toUpperCase();
    return this.routeOf(method === "HEAD" ? "GET" : method, step.path.replace(/\{\{[^}]+\}\}/g, "x"))?.key ?? `${method} ${step.path}`;
  }

  private build(step: RequestStep, run: SideRun) {
    const method = (step.method ?? "GET").toUpperCase();
    const target = fill(step.path, run.vars);
    const headers: Record<string, string> = {};
    if (step.as !== "__none") {
      const actor = step.as ?? "anon";
      if (!run.jars.has(actor)) run.jars.set(actor, new CookieJar());
      const cookie = run.jars.get(actor)!.headerFor(target);
      if (cookie) headers.cookie = cookie;
    }
    for (const [name, value] of Object.entries(step.headers ?? {})) headers[name.toLowerCase()] = fill(value, run.vars);
    if (step.htmx) headers["hx-request"] = "true";
    if (step.htmx === "boost") headers["hx-boosted"] = "true";
    if (step.crossOrigin) {
      headers.origin = "http://evil.example";
      headers["sec-fetch-site"] = "cross-site";
    }
    let body: Buffer | string | undefined;
    if (step.json !== undefined) {
      const json = fillJson(step.json, run.vars);
      if (json && typeof json === "object" && !Array.isArray(json)) run.masker.registerSent(json);
      headers["content-type"] ??= "application/json";
      headers.accept ??= "application/json";
      body = JSON.stringify(json);
    } else if (step.form) {
      const form = Object.fromEntries(Object.entries(step.form).map(([key, value]) => [key, fill(String(value), run.vars)]));
      run.masker.registerSent(form);
      headers["content-type"] ??= "application/x-www-form-urlencoded";
      body = formEncode(form);
    } else if (step.multipart) {
      const built = multipartBody(step.multipart.parts.map((part) => (part.value === undefined ? part : { ...part, value: fill(part.value, run.vars) })));
      headers["content-type"] = built.contentType;
      body = built.body;
    } else if (step.body !== undefined) {
      body = Buffer.isBuffer(step.body) ? step.body : fill(step.body, run.vars);
    }
    return { method, target, headers, body };
  }

  private async request(step: RequestStep, where: string, index: number) {
    const { ported } = this.h.options;
    const key = this.keyOf(step);
    let aOnly = false;
    if (ported) {
      const usedThen = step.stream?.then && this.keyOf(step.stream.then);
      aOnly = !ported.includes(key) || (!!usedThen && !ported.includes(usedThen));
      if (!aOnly) {
        const need = NEEDS_MEMORY.find(([route]) => route.test(key));
        if (need && ![...this.runs.b.ran].some((ran) => need[1].test(ran))) {
          aOnly = true;
          const why = `${key}: needs ${need[1].source.replace(/[\\^$]/g, "")} in the same process, which is not in --routes or ran only on A`;
          if (!this.skipped.includes(why)) this.skipped.push(why);
        }
      }
      if (!aOnly && this.pending) {
        aOnly = true;
        const why = "steps made while an AI answer is held back: only A has that work running";
        if (!this.skipped.includes(why)) this.skipped.push(why);
      }
      if (!aOnly) await this.catchUp(index);
    }
    const sides: Side[] = aOnly ? ["a"] : ["a", "b"];
    const responses = {} as Record<Side, HttpResponse>;
    const sent = {} as Record<Side, string>;
    await Promise.all(sides.map(async (side) => {
      const run = this.runs[side];
      const { method, target, headers, body } = this.build(step, run);
      sent[side] = `${method} ${target}`;
      try {
        responses[side] = await request(run.host, run.port, target, {
          method, headers, body,
          timeoutMs: step.timeoutMs ?? 60_000,
          stream: step.stream && {
            events: step.stream.events ?? 1,
            maxMs: step.stream.maxMs ?? 2000,
            onFirst: step.stream.then && (async () => {
              const next = this.build(step.stream!.then!, run);
              await request(run.host, run.port, next.target, next);
            }),
          },
        });
      } catch (error) {
        throw new StepFailure(`side ${side.toUpperCase()} gave no answer: ${(error as Error).message}`, this.logTails(side));
      }
      if (step.as !== "__none") run.jars.get(step.as ?? "anon")!.ingest(responses[side].headers);
      run.ran.add(key);
    }));
    this.recordHit(key, this.scenario.id, responses.a.status, !aOnly);
    const expected = step.expectStatus === undefined ? null : [step.expectStatus].flat();
    if (expected && !expected.includes(responses.a.status)) {
      throw new StepFailure(`the scenario expects status ${expected.join(" or ")} but side A answered ${responses.a.status}`, clip(responses.a.body.toString("utf8"), 600));
    }
    if (step.expectBody && !responses.a.body.includes(step.expectBody)) {
      throw new StepFailure(`the scenario expects ${JSON.stringify(step.expectBody)} in side A's page`, clip(responses.a.body.toString("utf8"), 600), { "a.body": responses.a.body });
    }
    if (aOnly) {
      this.capture(step, "a", responses.a, this.runs.a.masker);
      this.behind = true;
      return;
    }
    await this.compare(where, step, responses, sent);
  }

  private recordHit(key: string, scenario: string, status: number, compared: boolean) {
    if (!this.h.sourceKeys.has(key)) return;
    this.hitRoutes.add(key);
    const hit = this.h.hits.get(key) ?? { statuses: new Set<number>(), scenarios: new Set<string>(), compared: 0 };
    hit.statuses.add(status);
    hit.scenarios.add(scenario);
    if (compared) hit.compared += 1;
    this.h.hits.set(key, hit);
  }

  private capture(step: RequestStep, side: Side, response: HttpResponse, masker: Masker) {
    for (const spec of step.captures ?? []) {
      const from = spec.from ?? "body";
      const source =
        from === "body" ? response.body.toString("utf8")
          : headerValues(response.headers, from === "location" ? "location" : from === "setcookie" ? "set-cookie" : spec.header!.toLowerCase()).join("\n");
      const match = new RegExp(spec.regex, spec.flags ?? "").exec(source);
      if (!match) throw new StepFailure(`side ${side.toUpperCase()}'s ${from} has no ${spec.name} (looked for ${spec.regex})`, clip(source, 800));
      const value = match[spec.group ?? 1] ?? match[0];
      this.runs[side].vars.set(spec.name, value);
      masker.registerCapture(value, spec.label);
    }
  }

  private async read(side: Side): Promise<Reading> {
    return { files: await readDbFiles(this.dbFile(side)), stubs: await this.lab.stubLog(side) };
  }

  /** What one side looks like, with labels for its random values. Works on a
   * copy of the labels, so a reading that is thrown away leaves none. */
  private view(side: Side, reading: Reading, step?: RequestStep, response?: HttpResponse): View {
    const run = this.runs[side];
    if (!sameFiles(run.files, reading.files)) {
      run.files = reading.files;
      run.snapshot = snapshotOf(reading.files, path.join(this.dir, `read-${side}.sqlite3`));
    }
    const masker = run.masker.clone();
    masker.registerSnapshot(run.snapshot!);
    if (step && response) this.capture(step, side, response, masker);
    const fresh = reading.stubs.slice(run.stubSeen);
    const partial = !!this.h.options.ported;
    return {
      masker,
      response: response && normalizeResponse(response, masker, step),
      stubs: byServer(fresh.filter((e) => !partial || e.server !== "http:8080").map((entry) => normalizeStub(entry, masker))),
      db: masker.maskSnapshot(run.snapshot!),
    };
  }

  private async compare(where: string, step?: RequestStep, responses?: Record<Side, HttpResponse>, sent?: Record<Side, string>) {
    let started = Date.now();
    let before: Record<Side, Reading> | undefined;
    let differences: string[] = [];
    let views = {} as Record<Side, View>;
    let first = true;
    let wasDifferent = false;
    while (true) {
      const now = await pair((side) => this.read(side));
      const still = !!before && SIDES.every((side) => sameFiles(before![side].files, now[side].files) && before![side].stubs.length === now[side].stubs.length);
      if (!still || first) {
        const working = Date.now();
        views = { a: this.view("a", now.a, step, responses?.a), b: this.view("b", now.b, step, responses?.b) };
        differences = this.differences(views, step?.departure);
        // Checking a password or key takes seconds here; that is not time the
        // servers were given to finish.
        started += Date.now() - working;
      }
      // One reading may fall between two writes; a second equal one shows
      // that nothing is under way. A read that changed nothing needs no
      // second look.
      const idle = SIDES.every((side) => sameFiles(this.last[side]?.files, now[side].files) && now[side].stubs.length === this.last[side]!.stubs.length);
      if (differences.length === 0 && (still || idle)) {
        this.last = now;
        break;
      }
      if (differences.length > 0) wasDifferent = true;
      if (Date.now() - started > SETTLE_MS && differences.length > 0) break;
      if (Date.now() - started > SETTLE_MS * 3) {
        this.notes.push(`${where}: the databases or stubs were still changing after ${SETTLE_MS * 3} ms`);
        break;
      }
      before = now;
      first = false;
      // A wrong answer stays wrong; only state may still arrive.
      if (step?.departure !== "answer" && views.a.response && views.b.response && views.a.response.status !== views.b.response.status) break;
      await sleep(POLL_MS);
    }
    if (differences.length > 0) {
      const raw: Record<string, string | Buffer> = {};
      for (const side of SIDES) {
        if (responses) {
          const r = responses[side];
          raw[`${side}.head`] = `${sent![side]}\n\n${r.version} ${r.status} ${r.reason}\n${r.headers.map(([n, v]) => `${n}: ${v}`).join("\n")}\n`;
          raw[`${side}.body`] = r.body;
          raw[`${side}.body.masked`] = views[side].response!.body;
        }
        raw[`${side}.stubs.json`] = JSON.stringify(views[side].stubs, null, 1);
        raw[`${side}.db.json`] = JSON.stringify(views[side].db, null, 1);
        raw[`${side}.log`] = this.runs[side].log + (this.lab.sides.get(side)?.output?.text() ?? "");
      }
      const kinds = [...new Set(differences.map((d) => /^(status|headers|body|framing|database|table|requests)/.exec(d)?.[1]).filter((k) => k !== undefined))]
        .map((k) => ({ table: "database rows", database: "database schema", requests: "outgoing requests", framing: "HTTP framing" })[k] ?? k);
      const lines = sent && sent.a !== sent.b ? [`A was asked ${sent.a}`, `B was asked ${sent.b}`] : [];
      const errorLog = responses && responses.b.status >= 500 && responses.a.status < 500 ? [this.logTails("b")] : [];
      throw new StepFailure([...new Set(kinds)].join(", ") + (kinds.length === 1 && !/rows|requests|headers/.test(kinds[0]!) ? " differs" : " differ"), [...lines, ...differences, ...errorLog].join("\n"), raw);
    }
    if (wasDifferent && Date.now() - started > 1000) this.notes.push(`${where}: the sides agreed only after ${Date.now() - started} ms`);
    for (const side of SIDES) {
      this.runs[side].masker = views[side].masker;
      this.runs[side].stubSeen = this.last[side]!.stubs.length;
    }
  }
  private last: Partial<Record<Side, Reading>> = {};

  private differences(views: Record<Side, View>, departure?: "body" | "answer"): string[] {
    const { options, migration33 } = this.h;
    const out: string[] = [];
    const [a, b] = [views.a.response, views.b.response];
    if (a && b && departure !== "answer") {
      // Accepted (A): reason phrase wording and header name case/order are not compared.
      if (compareStatusLine(a.statusLine) !== compareStatusLine(b.statusLine)) out.push(`status: A "${a.statusLine}", B "${b.statusLine}"`);
      if (!same(a.problems, b.problems)) out.push(`framing: A ${a.problems.join("; ") || "is fine"}, B ${b.problems.join("; ") || "is fine"}`);
      // Accepted (A): on an event stream Rust sends Transfer-Encoding: chunked
      // and Blood sends X-Accel-Buffering: no; both close the connection and
      // deliver the same events.
      const eventStream = (r: Normal) => r.headers.some(([name, value]) => name.toLowerCase() === "content-type" && value.toLowerCase().startsWith("text/event-stream"));
      const streamHeaders = eventStream(a) && eventStream(b);
      // Accepted (A): a body over the request limit gets Axum's text in Rust and
      // Blood's "Content Too Large\n" in text/plain; both are 413.
      const oversizedBody = (r: Normal) => r.status === 413 && (r.body === "Failed to buffer the request body: length limit exceeded" || r.body === "Content Too Large\n");
      const oversized413 = oversizedBody(a) && oversizedBody(b);
      const headersOf = (r: Normal) => {
        let hs = departure === "body" ? r.headers.filter(([name]) => name.toLowerCase() !== "content-length") : r.headers;
        if (streamHeaders) hs = hs.filter(([name]) => !["transfer-encoding", "x-accel-buffering"].includes(name.toLowerCase()));
        if (oversized413) hs = hs.map(([name, value]) => name.toLowerCase() === "content-type" ? [name, value.split(";")[0].trim()] : [name, value]);
        return compareHeaders(hs);
      };
      if (!same(headersOf(a), headersOf(b))) out.push(headerDiff(headersOf(a), headersOf(b)).join("\n"));
      if (departure !== "body" && !oversized413 && a.body !== b.body) out.push(textDiff("body", a.body, b.body));
    }
    let [da, db] = [views.a.db, views.b.db];
    if (migration33) [da, db] = migration33.reconcile(da, db);
    if (options.ported || options.ignoreTables) {
      const ignored = [...(options.ignoreTables ?? []), ...(options.ported ? BACKGROUND_TABLES : [])];
      const keep = (s: MaskedSnapshot) => ({ ...s, tables: Object.fromEntries(Object.entries(s.tables).filter(([name]) => !ignored.includes(name))) });
      [da, db] = [keep(da), keep(db)];
    }
    if (!same(da, db)) out.push(...dbDiff(da, db).join("\n").split(/\n(?=table |database )/));
    if (departure !== "answer" && !same(views.a.stubs, views.b.stubs)) out.push(stubDiff(views.a.stubs, views.b.stubs).join("\n"));
    return out;
  }

  private async raw(step: RawStep, where: string) {
    const answers = await pair(async (side) => {
      const run = this.runs[side];
      const cookie = step.as ? (run.jars.get(step.as)?.headerFor("/") ?? "") : "";
      const vars = new Map([...run.vars, ["cookie", cookie]]);
      return rawExchange(run.host, run.port, Buffer.from(fill(step.bytes, vars), "latin1"));
    });
    await this.compare(where);
    if (step.departure === "cl-and-te") {
      const statusOf = (side: Side) => /^HTTP\/\d\.\d (\d{3})/.exec(answers[side].data.toString("latin1"))?.[1];
      if (statusOf("a") !== "415" || statusOf("b") !== "400" || !answers.a.closed || !answers.b.closed) {
        throw new StepFailure(
          "both length headers: accepted departure expects Rust 415 and Blood 400, both closed",
          `A=${statusOf("a")} closed=${answers.a.closed}; B=${statusOf("b")} closed=${answers.b.closed}`,
          { "a.raw": answers.a.data, "b.raw": answers.b.data },
        );
      }
      return;
    }
    const shown = (side: Side) => {
      const text = this.runs[side].masker.maskText(answers[side].data.toString("latin1"));
      return normalizeRawResponses(Buffer.from(text, "latin1")) + (answers[side].closed ? "(closed)" : "(left open)");
    };
    if (shown("a") !== shown("b")) throw new StepFailure("the bytes on the connection differ", textDiff("bytes", shown("a"), shown("b")), { "a.raw": answers.a.data, "b.raw": answers.b.data });
  }

  logTails(only?: Side): string {
    return SIDES.filter((side) => !only || side === only)
      .map((side) => `last output of server ${side.toUpperCase()}:\n${indent(this.lab.sides.get(side)?.output?.tail(12) || "(nothing)", "  ")}`)
      .join("\n");
  }

  /** What is left after both servers stopped. */
  async finish() {
    if (this.scenario.dropped) {
      const left = await pair((side) => this.lab.stopServer(side));
      if (![0, 137, 143].includes(left.b.exitCode)) throw new StepFailure(`dropped audit: server B ended with exit code ${left.b.exitCode}`, this.logTails("b"));
      return;
    }
    if (this.h.options.ported) return;
    await this.compare("when the scenario ended");
    const files = { a: this.lab.dataFiles("a"), b: this.lab.dataFiles("b") };
    const left = await pair((side) => this.lab.stopServer(side));
    const problems: string[] = [];
    const masked = (side: Side, names: string[]) => names.map((name) => this.runs[side].masker.maskText(name).replace(/<uuid:[0-9a-f]+>/g, "<uuid>")).sort();
    if (!same(masked("a", files.a), masked("b", files.b))) problems.push(`files in the data directory:\n  A: ${files.a.join(", ")}\n  B: ${files.b.join(", ")}`);
    const app = (side: Side) => masked(side, left[side]!.tmp.filter((name) => name.includes("kindle-recipes")));
    if (!same(app("a"), app("b"))) problems.push(`files left in /tmp:\n  A: ${app("a").join(", ") || "(none)"}\n  B: ${app("b").join(", ") || "(none)"}`);
    // 0 and 143 are a server that stops by itself, 137 one that was killed.
    for (const side of SIDES) if (![0, 137, 143].includes(left[side]!.exitCode)) problems.push(`server ${side.toUpperCase()} ended with exit code ${left[side]!.exitCode}`);
    const leaks = {} as Record<Side, Set<string>>;
    for (const side of SIDES) {
      const log = this.runs[side].log + left[side]!.log + (side === "b" ? (this.proxy?.logText ?? "") : "");
      leaks[side] = new Set([...this.runs[side].masker.secrets()].filter(([raw]) => log.includes(raw)).map(([, label]) => label));
      const panics = log.split("\n").filter((line) => /panicked at|thread '.*' panicked|runtime error|segmentation fault/i.test(line));
      if (panics.length > 0) problems.push(`server ${side.toUpperCase()} crashed inside a request: ${clip(panics[0], 400)}`);
    }
    for (const label of leaks.b) if (!leaks.a.has(label)) problems.push(`server B's log holds a secret: ${label}`);
    for (const label of leaks.a) this.notes.push(`server A's log holds a secret: ${label}`);
    // Closed cleanly or not, the files must be a sound database that says the
    // same as the running server did.
    const views = {} as Record<Side, MaskedSnapshot>;
    for (const side of SIDES) {
      const snapshot = snapshotOf(await readDbFiles(this.dbFile(side)), path.join(this.dir, `read-${side}.sqlite3`), true);
      views[side] = this.runs[side].masker.maskSnapshot(snapshot);
    }
    const [da, db] = this.h.migration33 ? this.h.migration33.reconcile(views.a, views.b) : [views.a, views.b];
    if (!same(da, db)) problems.push(...dbDiff(da, db));
    if (problems.length > 0) throw new StepFailure("after both servers stopped", problems.join("\n"), { "a.log": this.runs.a.log + left.a!.log, "b.log": this.runs.b.log + left.b!.log });
  }

  async dispose() {
    await this.proxy?.close();
    await pair((side) => this.lab.stopServer(side));
    rmSync(this.dir, { recursive: true, force: true });
    for (const side of SIDES) rmSync(`${path.join(this.dir, side)}-clock`, { recursive: true, force: true });
  }
}

class Harness {
  options: HarnessOptions;
  lab: Lab;
  manifest = loadManifest();
  seed: DbSnapshot;
  sourceRoutes = parseSourceRoutes(REPO_ROOT);
  sourceKeys: Set<string>;
  hits = new Map<string, { statuses: Set<number>; scenarios: Set<string>; compared: number }>();
  migration33?: Migration33;
  steps = 0;

  constructor(options: HarnessOptions) {
    this.options = options;
    this.lab = new Lab({ noMail: options.noMail });
    this.sourceKeys = new Set(this.sourceRoutes.map((route) => route.key));
    this.seed = readSnapshot(SEED_DB);
    if (options.migration33) this.migration33 = new Migration33(path.resolve(options.migration33), REPO_ROOT);
    const unknown = (options.ported ?? []).filter((key) => !this.sourceKeys.has(key));
    if (unknown.length > 0) throw new Error(`--routes names routes the source does not have: ${unknown.join(", ")} (write them as in run.ts --list-routes)`);
  }
}

function selectScenarios(all: Scenario[], options: HarnessOptions): Scenario[] {
  let picked = all;
  if (options.only) {
    const wanted = options.only.split(",").map((part) => part.trim());
    const unknown = wanted.filter((name) => !all.some((s) => s.group === name || s.id === name));
    if (unknown.length > 0) throw new Error(`--only: no scenario or group named ${unknown.join(", ")} (see run.ts --list)`);
    picked = all.filter((s) => wanted.includes(s.group) || wanted.includes(s.id));
  }
  if (options.ported) picked = picked.filter((s) => s.routes.some((key) => options.ported!.includes(key)));
  if (options.plants) picked = picked.filter((s) => options.plants!.some((p) => p.scenario === s.id));
  if (picked.length === 0) throw new Error("no scenario matches these options");
  return picked;
}

export async function runHarness(options: HarnessOptions): Promise<any> {
  const h = new Harness(options);
  const { scenarios } = await import("./scenarios.ts");
  const all: Scenario[] = scenarios;
  const declared = new Set(all.flatMap((s) => s.routes));
  const selected = selectScenarios(all, options);
  const startedAt = Date.now();
  const failuresDir = options.failuresDir ?? path.join(HERE, "results", "failures");
  if (!options.plants) rmSync(failuresDir, { recursive: true, force: true });
  const results: any[] = [];
  const rules: Record<string, number> = {};
  const fired: string[] = [];
  h.lab.cleanOnSignal();
  try {
    await h.lab.init([options.a, options.b]);
    const jobs: { scenario: Scenario; plant?: PlantRule }[] = options.plants
      ? options.plants.map((plant) => ({ scenario: all.find((s) => s.id === plant.scenario)!, plant }))
      : selected.map((scenario) => ({ scenario }));
    for (const { scenario, plant } of jobs) {
      const began = Date.now();
      const run = new ScenarioRun(h, scenario, plant);
      let failure: StepFailure | null = null;
      try {
        await run.start();
        await run.run();
        await run.finish();
        const missed = options.ported ? [] : scenario.routes.filter((key) => !run.hitRoutes.has(key));
        if (missed.length > 0) throw new StepFailure(`the scenario never requested ${missed.join(", ")}`);
      } catch (error: any) {
        failure = error instanceof StepFailure ? error : new StepFailure(String(error?.message ?? error));
      }
      for (const side of SIDES) {
        for (const [rule, count] of Object.entries(run.runs[side]?.masker.counts ?? {})) rules[rule] = (rules[rule] ?? 0) + count;
      }
      fired.push(...(run.proxy?.fired ?? []));
      await run.dispose();
      const result: any = {
        id: scenario.id, group: scenario.group, description: scenario.description,
        status: failure ? "failed" : scenario.dropped ? "dropped" : "passed",
        ...(scenario.dropped ? { reason: scenario.dropped } : {}),
        steps: scenario.steps.length, durationMs: Date.now() - began,
        notes: run.notes, skipped: run.skipped, ...(plant ? { plant: plant.id } : {}),
      };
      if (failure) {
        result.failure = failure.message;
        result.diff = failure.detail;
        if (!options.plants && Object.keys(failure.raw).length > 0) {
          const dir = path.join(failuresDir, scenario.id);
          mkdirSync(dir, { recursive: true });
          for (const [name, content] of Object.entries(failure.raw)) writeFileSync(path.join(dir, name), content);
          result.files = path.relative(REPO_ROOT, dir);
        }
      }
      results.push(result);
      if (!options.quiet) {
        const label = failure ? "FAIL" : scenario.dropped ? "DROPPED" : "PASS";
        console.log(`${label} ${scenario.group}/${scenario.id} (${scenario.steps.length} steps, ${result.durationMs} ms)${scenario.dropped && !failure ? ` — ${scenario.dropped}` : ""}`);
        if (failure) console.log(indent([failure.message, failure.detail, ...(result.files ? [`both sides in full: ${result.files}/`] : [])].filter(Boolean).join("\n"), "    "));
        for (const note of run.notes) console.log(`    note: ${note}`);
        for (const why of run.skipped) console.log(`    not compared: ${why}`);
      }
    }
  } finally {
    await h.lab.cleanup();
  }
  const count = (status: string) => results.filter((r) => r.status === status).length;
  const report = {
    a: options.a, b: options.b, only: options.only ?? null, ported: options.ported ?? null,
    startedAt: new Date(startedAt).toISOString(), durationMs: Date.now() - startedAt,
    summary: {
      scenarios: results.length, passed: count("passed"), failed: count("failed"), dropped: count("dropped"), steps: h.steps,
      sourceRoutes: h.sourceRoutes.length,
      hitRoutes: h.hits.size,
      undeclared: [...h.sourceKeys].filter((key) => !declared.has(key)),
      stale: [...declared].filter((key) => !h.sourceKeys.has(key)),
      neverRequested: [...h.sourceKeys].filter((key) => !h.hits.has(key)),
    },
    rules: Object.fromEntries(Object.entries(rules).sort(([a], [b]) => a.localeCompare(b))),
    scenarios: results,
    coverage: h.sourceRoutes.map(({ key }) => {
      const hit = h.hits.get(key);
      return { key, compared: hit?.compared ?? 0, statuses: [...(hit?.statuses ?? [])].sort(), scenarios: [...(hit?.scenarios ?? [])].sort() };
    }),
    plantsFired: fired,
  };
  if (options.jsonPath) {
    mkdirSync(path.dirname(options.jsonPath), { recursive: true });
    writeFileSync(options.jsonPath, JSON.stringify(report, null, 2));
  }
  return report;
}

export function printSummary(report: any): void {
  const { summary } = report;
  console.log(`\nSUMMARY: ${summary.passed}/${summary.scenarios} scenarios passed, ${summary.steps} steps, ${summary.hitRoutes}/${summary.sourceRoutes} routes requested, ${Math.round(report.durationMs / 1000)} s`);
  if (report.ported) {
    const by = new Map(report.coverage.map((c: any) => [c.key, c.compared]));
    console.log(`PARTIAL RUN of ${report.ported.length} routes. Not compared: every other route, embeddings requests, ${BACKGROUND_TABLES.join(", ")}, startup, shutdown and logs. This is no gate; run it without --routes for that.`);
    const none = report.ported.filter((key: string) => !by.get(key));
    if (none.length > 0) console.log(`NEVER COMPARED: ${none.join(", ")}`);
  } else if (!report.only) {
    if (summary.undeclared.length > 0) console.log(`ROUTES WITHOUT A SCENARIO: ${summary.undeclared.join(", ")}`);
    if (summary.stale.length > 0) console.log(`SCENARIO ROUTES THE SOURCE DOES NOT HAVE: ${summary.stale.join(", ")}`);
    if (summary.neverRequested.length > 0) console.log(`ROUTES NEVER REQUESTED: ${summary.neverRequested.join(", ")}`);
    const refused = report.coverage.filter((c: any) => c.statuses.length > 0 && !c.statuses.some((s: number) => s < 400));
    if (refused.length > 0) console.log(`ROUTES THAT ONLY EVER REFUSED: ${refused.map((c: any) => `${c.key} (${c.statuses.join(",")})`).join(", ")}`);
  }
  console.log(`VALUES LABELLED OR CHECKED INSTEAD OF COMPARED: ${Object.entries(report.rules).map(([rule, n]) => `${rule} ${n}`).join(", ") || "none"}`);
  const dropped = report.scenarios.filter((s: any) => s.status === "dropped");
  if (dropped.length > 0) {
    console.log(`DROPPED (${dropped.length}):`);
    for (const d of dropped) console.log(`  ${d.group}/${d.id}: ${d.reason}`);
  }
  const failed = report.scenarios.filter((s: any) => s.status === "failed");
  if (failed.length > 0) {
    console.log(`FAILED (${failed.length}):`);
    for (const f of failed) console.log(`  ${f.group}/${f.id}: ${f.failure}`);
    console.log(`Repeat one with --only ${failed[0].id}. Side A is ${report.a}, side B is ${report.b}.`);
  }
}
