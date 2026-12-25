// Plants one difference per scenario on side B, to prove the harness reports
// it. A plain TCP relay in front of server B: it sees whole answers as bytes,
// so it can also break the framing, and it can change B's database, stub log,
// data directory or printed log at the moment an answer passes.
import net from "node:net";
import { DatabaseSync } from "node:sqlite";
import { writeFileSync } from "node:fs";
import path from "node:path";

export interface Message {
  statusLine: string;
  headers: [string, string][];
  body: Buffer;
}

export interface PlantRule {
  id: string;
  what: string;
  scenario: string;
  /** Matches "METHOD /path"; the first match is changed unless `nth` is set. */
  on: RegExp;
  nth?: number;
  /** Changes the parsed answer. Content-Length follows unless `keepLength`. */
  answer?: (message: Message) => void;
  keepLength?: boolean;
  /** Changes the answer's raw bytes. */
  bytes?: (raw: Buffer) => Buffer;
  /** Changes the request before the server sees it. */
  request?: (raw: Buffer) => Buffer;
  /** Runs on B's database, with the sync triggers out of the way. */
  sql?: string | string[];
  /** Changes B's stub log: sent to the stub's /__tamper. */
  stub?: Record<string, unknown>;
  /** Relays a stream's first event and swallows the rest. */
  firstEventOnly?: boolean;
  log?: string;
  file?: string;
  /** What the report must say for the difference to count as found. */
  expect: RegExp;
}

interface Options {
  targetHost: string;
  targetPort: number;
  plants: PlantRule[];
  scenario: string;
  dbFile: string;
  lab: { stubControl(side: "a" | "b", action: string, body?: unknown): Promise<any> };
}

export function parse(raw: Buffer): Message {
  const end = raw.indexOf("\r\n\r\n", 0, "latin1");
  const [statusLine, ...lines] = raw.toString("latin1", 0, end).split("\r\n");
  return { statusLine, headers: lines.map((l): [string, string] => [l.slice(0, l.indexOf(":")), l.slice(l.indexOf(":") + 1).trim()]), body: raw.subarray(end + 4) };
}

export function write(message: Message): Buffer {
  return Buffer.concat([Buffer.from(`${[message.statusLine, ...message.headers.map(([n, v]) => `${n}: ${v}`)].join("\r\n")}\r\n\r\n`, "latin1"), message.body]);
}

export class PlantProxy {
  targetHost: string;
  port = 0;
  fired: string[] = [];
  logText = "";
  private seen = new Map<string, number>();
  private options: Options;
  private server?: net.Server;
  private open = new Set<net.Socket>();

  constructor(options: Options) {
    this.options = options;
    this.targetHost = options.targetHost;
  }

  async start() {
    this.server = net.createServer({ allowHalfOpen: true }, (client) => this.relay(client));
    await new Promise<void>((resolve) => this.server!.listen(0, "127.0.0.1", resolve));
    this.port = (this.server.address() as net.AddressInfo).port;
  }

  async close() {
    for (const socket of this.open) socket.destroy();
    await new Promise<void>((resolve) => (this.server ? this.server.close(() => resolve()) : resolve()));
  }

  private relay(client: net.Socket) {
    this.open.add(client);
    client.on("close", () => this.open.delete(client));
    client.on("error", () => {});
    let head = Buffer.alloc(0);
    const first = (chunk: Buffer) => {
      head = Buffer.concat([head, chunk]);
      const eol = head.indexOf("\r\n");
      if (eol < 0) return;
      client.off("data", first);
      client.pause();
      const [method, target] = head.toString("latin1", 0, eol).split(" ");
      const rules = this.options.plants.filter((plant) => {
        if (plant.scenario !== this.options.scenario || !plant.on.test(`${method} ${target}`)) return false;
        const n = (this.seen.get(plant.id) ?? 0) + 1;
        this.seen.set(plant.id, n);
        return n === (plant.nth ?? 1);
      });
      this.forward(client, head, rules).catch(() => client.destroy());
    };
    client.on("data", first);
  }

  private async forward(client: net.Socket, head: Buffer, rules: PlantRule[]) {
    const upstream = net.connect({ host: this.targetHost, port: this.options.targetPort, allowHalfOpen: true });
    this.open.add(upstream);
    upstream.on("error", () => client.destroy());
    upstream.on("close", () => this.open.delete(upstream));
    if (rules.length === 0) {
      upstream.write(head);
      client.pipe(upstream);
      upstream.pipe(client);
      return;
    }
    const requestRules = rules.filter((rule) => rule.request);
    if (requestRules.length > 0) {
      // Small form posts only: the whole request is in the first packets.
      client.on("data", (chunk: Buffer) => { head = Buffer.concat([head, chunk]); });
      client.resume();
      await new Promise((resolve) => setTimeout(resolve, 60));
      const message = parse(head);
      let raw = write(message);
      for (const rule of requestRules) raw = rule.request!(raw);
      const changed = parse(raw);
      for (const header of changed.headers) if (header[0].toLowerCase() === "content-length") header[1] = String(changed.body.length);
      upstream.write(write(changed));
    } else {
      upstream.write(head);
      client.pipe(upstream);
    }
    const streamed = rules.find((rule) => rule.firstEventOnly);
    if (streamed) {
      let seen = "";
      upstream.on("data", (chunk: Buffer) => {
        const already = seen.includes("\n\n");
        seen += chunk.toString("latin1");
        if (!already) client.write(chunk);
        else if (!this.fired.includes(streamed.id)) this.fired.push(streamed.id);
      });
      return;
    }
    const chunks: Buffer[] = [];
    upstream.on("data", (chunk: Buffer) => chunks.push(chunk));
    await new Promise((resolve) => upstream.once("end", resolve));
    let raw: Buffer = Buffer.concat(chunks);
    for (const rule of rules) {
      const before = raw;
      if (rule.answer) {
        const message = parse(raw);
        const length = message.body.length;
        rule.answer(message);
        if (!rule.keepLength && message.body.length !== length) {
          for (const header of message.headers) if (header[0].toLowerCase() === "content-length") header[1] = String(message.body.length);
        }
        raw = write(message);
      }
      if (rule.bytes) raw = rule.bytes(raw);
      if (rule.sql) this.sql([rule.sql].flat());
      if (rule.stub) await this.options.lab.stubControl("b", "tamper", rule.stub);
      if (rule.log) this.logText += rule.log;
      if (rule.file) writeFileSync(path.join(path.dirname(this.options.dbFile), rule.file), "left over");
      const acted = !raw.equals(before) || rule.sql || rule.stub || rule.log || rule.file || rule.request;
      if (acted) this.fired.push(rule.id);
      else console.log(`plant ${rule.id} matched but changed nothing`);
    }
    client.end(raw);
  }

  private sql(statements: string[]) {
    // Side B is the Rust server here, so sharing its file is safe.
    const db = new DatabaseSync(this.options.dbFile);
    try {
      db.exec("PRAGMA busy_timeout=3000; PRAGMA foreign_keys=OFF; BEGIN IMMEDIATE");
      const own = statements.some((s) => /TRIGGER/i.test(s));
      const triggers = own ? [] : (db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger'").all() as { name: string; sql: string }[]);
      for (const t of triggers) db.exec(`DROP TRIGGER ${t.name}`);
      let changed = 0;
      for (const sql of statements) {
        if (/^(update|insert|delete)/i.test(sql)) changed += Number(db.prepare(sql).run().changes);
        else { db.exec(sql); changed += 1; }
      }
      for (const t of triggers) db.exec(t.sql);
      db.exec("COMMIT");
      if (changed === 0) throw new Error(`planted SQL changed no row: ${statements.join("; ")}`);
    } catch (error) {
      console.log(String(error));
      throw error;
    } finally {
      db.close();
    }
  }
}
