// What a scenario is made of, and the options of a run.
import type { MultipartPart } from "./http-client.ts";
import type { PlantRule } from "./plant-proxy.ts";

export interface CaptureSpec {
  name: string;
  label: string;
  from?: "body" | "location" | "header" | "setcookie";
  header?: string;
  regex: string;
  flags?: string;
  group?: number;
}

export interface RequestStep {
  op?: "request";
  /** Whose cookie jar to use; "__none" sends no cookies. */
  as?: string;
  method?: string;
  path: string;
  headers?: Record<string, string>;
  form?: Record<string, string | number | boolean>;
  json?: unknown;
  body?: string | Buffer;
  multipart?: { parts: MultipartPart[] };
  htmx?: false | "request" | "boost";
  crossOrigin?: boolean;
  /** Reads `events` server-sent events. `then` is sent by the same actor once
   * the first one has arrived, to cause the next. */
  stream?: { events?: number; maxMs?: number; then?: RequestStep };
  timeoutMs?: number;
  captures?: CaptureSpec[];
  expectStatus?: number | number[];
  /** Text both answers must hold, so a scenario proves it reached the page it
   * is about and not an error page with the same status. */
  expectBody?: string;
  /** An accepted departure recorded in README.md: `"body"` compares status,
   * headers (except Content-Length), cookies and database but not the HTML body;
   * `"answer"` compares only the database (an answer and its outgoing requests
   * differ by design, e.g. a removed subscription route). */
  departure?: "body" | "answer";
}

/** Exact bytes on one connection, for keep-alive, chunked and broken requests. */
export interface RawStep {
  op: "raw";
  name: string;
  /** Route keys ("GET /x") this step covers. */
  bytes: string;
  as?: string;
  /** An accepted wire departure recorded in README.md: Rust lets a chunked
   * body override Content-Length and reaches the form check (415 here); Blood
   * rejects both length headers with an empty 400. */
  departure?: "cl-and-te";
}

/** Takes a value out of what the server sent a stub (a mailed link). */
export interface StubExtractStep {
  op: "stubExtract";
  server?: string;
  regex: string;
  flags?: string;
  group?: number;
  save: string;
  label: string;
  timeoutMs?: number;
}

export interface WaitStubStep {
  op: "waitStub";
  server?: string;
  contains: string;
  min?: number;
  timeoutMs?: number;
}

export interface WaitDbStep {
  op: "waitDb";
  sql: string;
  min?: number;
  timeoutMs?: number;
}

/** Asks for a page until it holds `contains`, for progress that lives only in
 * the server's memory. Nothing is compared; request the page after it. */
export interface WaitPageStep {
  op: "waitPage";
  as: string;
  path: string;
  contains: string;
  timeoutMs?: number;
}

export interface SleepStep {
  op: "sleep";
  ms: number;
}

/** Makes a stub port hold its answers, so state while work is pending can be
 * compared; `release` lets them go. */
export interface HoldStep {
  op: "hold" | "release";
  server: string;
}

/** Changes what the stubs answer from here on. */
export interface StubSetStep {
  op: "stubSet";
  set: Record<string, unknown>;
}

/** Stops and starts both servers on their own data, optionally later. */
export interface RestartStep {
  op: "restart";
  now?: string;
}

/** Moves both servers' wall clock while they run. */
export interface ClockStep {
  op: "clock";
  now: string;
}

export type Step =
  | RequestStep
  | RawStep
  | StubExtractStep
  | WaitStubStep
  | WaitDbStep
  | WaitPageStep
  | SleepStep
  | HoldStep
  | StubSetStep
  | RestartStep
  | ClockStep;

export interface Scenario {
  id: string;
  group: string;
  description: string;
  routes: string[];
  steps: Step[];
  /** The feature this scenario exercises is dropped by design in Blood. The
   * reason is reported, and a Blood-only sanity audit runs instead of comparing
   * sides: sensible pages (never 5xx), no dead internal links, no dropped UI. */
  dropped?: string;
  /** Start with an empty data directory. */
  fresh?: boolean;
  env?: Record<string, string>;
  /** Run on both fixture copies before the servers start. */
  seedSql?: string[];
}

export interface HarnessOptions {
  a: string;
  b: string;
  only?: string;
  jsonPath?: string;
  quiet?: boolean;
  /** Runs each plant's scenario once per plant, with that plant on side B. */
  plants?: PlantRule[];
  /** Route keys side B already has; every other step runs on A alone. */
  ported?: string[];
  /** Tables not compared (partial runs only). */
  ignoreTables?: string[];
  /** Path of 0033_*.sql when side B has it and side A has not. */
  migration33?: string;
  failuresDir?: string;
  /** Leave RESEND_API_KEY, RESEND_*, and PUBLIC_BASE_URL out of both servers. */
  noMail?: boolean;
}
