// Raw HTTP/1.1 client. It parses the bytes itself, because Node's client hides
// what a new server is most likely to get wrong: a Content-Length that does not
// match the body, a body on HEAD or 304, bytes after the message, a broken
// chunk, a connection left open after "Connection: close".
import net from "node:net";

export interface HttpResponse {
  status: number;
  reason: string;
  version: string;
  headers: [string, string][];
  body: Buffer;
  /** Framing faults, in words. Compared like any other part of the answer. */
  problems: string[];
}

export interface StreamOptions {
  /** Stop after this many server-sent events (blank-line separated). */
  events?: number;
  stopAfter?: string;
  maxMs?: number;
  /** Called once the first event has arrived, to cause the next one. */
  onFirst?: () => Promise<void>;
}

export interface RequestOptions {
  method?: string;
  headers?: Record<string, string>;
  body?: Buffer | string;
  timeoutMs?: number;
  stream?: StreamOptions;
}

export interface Cookie {
  name: string;
  value: string;
  path: string;
  order: number;
}

export class CookieJar {
  private cookies = new Map<string, Cookie>();
  private nextOrder = 0;

  clone(): CookieJar {
    const copy = new CookieJar();
    for (const [name, cookie] of this.cookies) copy.cookies.set(name, { ...cookie });
    copy.nextOrder = this.nextOrder;
    return copy;
  }

  set(name: string, value: string, path = "/") {
    this.cookies.set(name, { name, value, path, order: this.cookies.get(name)?.order ?? this.nextOrder++ });
  }

  ingest(headers: [string, string][]) {
    for (const [name, value] of headers) {
      if (name.toLowerCase() !== "set-cookie") continue;
      const parts = value.split(";").map((p) => p.trim());
      const first = parts.shift() ?? "";
      const eq = first.indexOf("=");
      if (eq === -1) continue;
      const cookieName = first.slice(0, eq).trim();
      const cookieValue = first.slice(eq + 1);
      let path = "/";
      let maxAge: number | null = null;
      for (const attr of parts) {
        const aeq = attr.indexOf("=");
        const key = (aeq === -1 ? attr : attr.slice(0, aeq)).trim().toLowerCase();
        const val = aeq === -1 ? "" : attr.slice(aeq + 1).trim();
        if (key === "path") path = val || "/";
        else if (key === "max-age") {
          const parsed = Number.parseInt(val, 10);
          if (Number.isFinite(parsed)) maxAge = parsed;
        }
      }
      if ((maxAge !== null && maxAge <= 0) || cookieValue === "") this.cookies.delete(cookieName);
      else this.set(cookieName, cookieValue, path);
    }
  }

  headerFor(path: string): string | undefined {
    const pathOnly = path.split("?")[0];
    const entries = [...this.cookies.values()]
      .filter((c) => {
        if (pathOnly === c.path) return true;
        if (!pathOnly.startsWith(c.path)) return false;
        return c.path.endsWith("/") || pathOnly[c.path.length] === "/";
      })
      .sort((a, b) => b.path.length - a.path.length || a.order - b.order);
    if (entries.length === 0) return undefined;
    return entries.map((c) => `${c.name}=${c.value}`).join("; ");
  }

  get(name: string): string | undefined {
    return this.cookies.get(name)?.value;
  }

  names(): string[] {
    return [...this.cookies.keys()];
  }
}

interface Parsed {
  response: HttpResponse;
  /** The whole message has arrived. */
  complete: boolean;
  /** The message only ends when the connection does. */
  untilClose: boolean;
  /** Offset just past the message. */
  end: number;
}

/** Parses the message at `from`; null while its head is incomplete. */
function parseMessage(data: Buffer, from: number, method: string, closed: boolean): Parsed | null {
  const headEnd = data.indexOf("\r\n\r\n", from, "latin1");
  if (headEnd === -1) return null;
  const lines = data.toString("latin1", from, headEnd).split("\r\n");
  const problems: string[] = [];
  const statusLine = /^(HTTP\/\d\.\d) (\d{3})(?: (.*))?$/.exec(lines[0]);
  if (!statusLine) problems.push(`malformed status line ${JSON.stringify(lines[0].slice(0, 80))}`);
  const headers: [string, string][] = [];
  for (const line of lines.slice(1)) {
    const colon = line.indexOf(":");
    if (colon <= 0 || /\s/.test(line.slice(0, colon))) {
      problems.push(`malformed header line ${JSON.stringify(line.slice(0, 80))}`);
      continue;
    }
    headers.push([line.slice(0, colon), line.slice(colon + 1).trim()]);
  }
  const status = statusLine ? Number(statusLine[2]) : 0;
  const values = (name: string) => headers.filter(([k]) => k.toLowerCase() === name).map(([, v]) => v);
  const lengths = values("content-length");
  const chunked = values("transfer-encoding").some((v) => /\bchunked\b/i.test(v));
  if (new Set(lengths).size > 1) problems.push(`conflicting Content-Length ${lengths.join(", ")}`);
  if (chunked && lengths.length > 0) problems.push("both Transfer-Encoding and Content-Length");
  const start = headEnd + 4;
  const make = (body: Buffer, complete: boolean, untilClose: boolean, end: number): Parsed => ({
    response: {
      status,
      reason: statusLine?.[3] ?? "",
      version: statusLine?.[1] ?? "",
      headers,
      body,
      problems,
    },
    complete,
    untilClose,
    end,
  });
  if (method === "HEAD" || status === 204 || status === 304 || (status >= 100 && status < 200)) {
    return make(Buffer.alloc(0), true, false, start);
  }
  if (chunked) {
    const parts: Buffer[] = [];
    let at = start;
    while (true) {
      const eol = data.indexOf("\r\n", at, "latin1");
      if (eol === -1) break;
      const sizeText = data.toString("latin1", at, eol).split(";")[0].trim();
      if (!/^[0-9a-f]+$/i.test(sizeText)) {
        problems.push(`malformed chunk size ${JSON.stringify(sizeText.slice(0, 20))}`);
        return make(Buffer.concat(parts), true, false, data.length);
      }
      const size = Number.parseInt(sizeText, 16);
      if (size === 0) {
        const end = data.indexOf("\r\n\r\n", eol, "latin1");
        if (end === -1) break;
        return make(Buffer.concat(parts), true, false, end + 4);
      }
      if (data.length < eol + 2 + size + 2) {
        parts.push(data.subarray(eol + 2, Math.min(data.length, eol + 2 + size)));
        break;
      }
      parts.push(data.subarray(eol + 2, eol + 2 + size));
      if (data.toString("latin1", eol + 2 + size, eol + 4 + size) !== "\r\n") problems.push("chunk without its CRLF");
      at = eol + 4 + size;
    }
    if (closed) problems.push("connection closed inside a chunked body");
    return make(Buffer.concat(parts), closed, false, data.length);
  }
  if (lengths.length > 0) {
    const length = Number(lengths[0]);
    if (!/^\d+$/.test(lengths[0])) problems.push(`malformed Content-Length ${lengths[0]}`);
    if (data.length - start >= length) return make(data.subarray(start, start + length), true, false, start + length);
    if (closed) problems.push(`Content-Length says ${length} but only ${data.length - start} bytes came`);
    return make(data.subarray(start), closed, false, data.length);
  }
  return make(data.subarray(start), closed, true, data.length);
}

function countEvents(body: Buffer): number {
  return body.toString("latin1").split("\n\n").length - 1;
}

/** Cuts a streamed body just past its n-th event, so late bytes do not vary it. */
function firstEvents(body: Buffer, count: number): Buffer {
  let at = 0;
  for (let i = 0; i < count; i += 1) {
    const next = body.indexOf("\n\n", at, "latin1");
    if (next === -1) return body;
    at = next + 2;
  }
  return body.subarray(0, at);
}

/** How long a server may keep the connection after a complete answer to a
 * "Connection: close" request before that counts as a difference. */
const CLOSE_GRACE_MS = 1500;

export function request(
  host: string,
  port: number,
  path: string,
  options: RequestOptions = {},
): Promise<HttpResponse> {
  const method = options.method ?? "GET";
  const headers: Record<string, string> = { ...(options.headers ?? {}) };
  const has = (name: string) => Object.keys(headers).some((h) => h.toLowerCase() === name);
  const body = options.body === undefined ? undefined : Buffer.isBuffer(options.body) ? options.body : Buffer.from(options.body);
  if (!has("host")) headers["host"] = `${host}:${port}`;
  if (!has("content-length") && !has("transfer-encoding") && (body !== undefined || method === "POST" || method === "PUT")) {
    headers["content-length"] = String(body?.length ?? 0);
  }
  if (!has("connection")) headers["connection"] = "close";
  const head = `${method} ${path} HTTP/1.1\r\n${Object.entries(headers).map(([k, v]) => `${k}: ${v}\r\n`).join("")}\r\n`;
  const stream = options.stream;

  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    let done = false;
    let graceTimer: NodeJS.Timeout | undefined;
    let firstSeen = false;
    const socket = net.connect({ host, port });
    const settle = (action: () => void) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      clearTimeout(graceTimer);
      socket.destroy();
      action();
    };
    const timer = setTimeout(() => {
      if (stream) return finish(false, "stream timeout");
      settle(() => reject(new Error(`request timed out: ${method} ${path}`)));
    }, stream ? (stream.maxMs ?? 2000) : (options.timeoutMs ?? 30_000));

    const parse = (closed: boolean) => {
      const data = chunks.length === 1 ? chunks[0] : Buffer.concat(chunks);
      let from = 0;
      let parsed = parseMessage(data, from, method, closed);
      while (parsed && parsed.response.status >= 100 && parsed.response.status < 200) {
        from = parsed.end;
        parsed = parseMessage(data, from, method, closed);
      }
      return { data, parsed };
    };
    const finish = (closed: boolean, note?: string) => {
      const { data, parsed } = parse(closed);
      if (!parsed) {
        return settle(() => reject(new Error(
          `no complete HTTP answer to ${method} ${path} (${data.length} bytes${note ? `, ${note}` : ""})`,
        )));
      }
      const response = parsed.response;
      if (note) response.problems.push(note);
      if (parsed.complete && !parsed.untilClose && data.length > parsed.end) {
        response.problems.push(`${data.length - parsed.end} bytes after the end of the message`);
      }
      if (stream) response.body = firstEvents(response.body, stream.events ?? 1);
      settle(() => resolve(response));
    };

    socket.on("connect", () => {
      socket.write(head, "latin1");
      if (body && body.length > 0) socket.write(body);
    });
    socket.on("data", (chunk: Buffer) => {
      if (done) return;
      chunks.push(chunk);
      if (stream) {
        const { parsed } = parse(false);
        if (!parsed) return;
        const events = countEvents(parsed.response.body);
        if (events >= 1 && !firstSeen) {
          firstSeen = true;
          stream.onFirst?.().catch((error) => settle(() => reject(error)));
        }
        const wanted = stream.stopAfter && !stream.events
          ? parsed.response.body.includes(stream.stopAfter)
          : events >= (stream.events ?? 1);
        if (wanted || parsed.complete) finish(false);
        return;
      }
      if (graceTimer) return;
      // Avoid re-parsing a large body on every packet.
      const { parsed } = parse(false);
      if (parsed?.complete) {
        graceTimer = setTimeout(() => finish(false, "connection left open after Connection: close"), CLOSE_GRACE_MS);
      }
    });
    socket.on("end", () => finish(true));
    socket.on("close", () => finish(true));
    socket.on("error", (error) => {
      // A server may refuse an oversized upload and reset the connection
      // after a complete answer.
      const { parsed } = parse(false);
      if (parsed?.complete) return finish(false);
      settle(() => reject(error));
    });
  });
}

/** Sends exact bytes and returns every byte that comes back, for keep-alive,
 * chunked uploads and malformed requests. Ends when the server closes or has
 * been silent for `idleMs`. */
export function rawExchange(host: string, port: number, bytes: Buffer, idleMs = 700, maxMs = 8000): Promise<{ data: Buffer; closed: boolean }> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    const socket = net.connect({ host, port });
    let idle: NodeJS.Timeout;
    let done = false;
    const end = (closed: boolean) => {
      if (done) return;
      done = true;
      clearTimeout(idle);
      clearTimeout(limit);
      socket.destroy();
      resolve({ data: Buffer.concat(chunks), closed });
    };
    const arm = () => {
      clearTimeout(idle);
      idle = setTimeout(() => end(false), idleMs);
    };
    const limit = setTimeout(() => end(false), maxMs);
    socket.on("connect", () => {
      socket.write(bytes);
      arm();
    });
    socket.on("data", (chunk: Buffer) => {
      chunks.push(chunk);
      arm();
    });
    socket.on("end", () => end(true));
    socket.on("close", () => end(true));
    socket.on("error", (error) => (chunks.length > 0 ? end(true) : reject(error)));
  });
}

export function formEncode(fields: Record<string, string | number | boolean>): string {
  return Object.entries(fields)
    .map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(String(value))}`)
    .join("&");
}

export interface MultipartPart {
  name: string;
  value?: string;
  filename?: string;
  contentType?: string;
  data?: Buffer;
}

export function multipartBody(parts: MultipartPart[], boundary = "----rr-parity-boundary-7f3a"): { body: Buffer; contentType: string } {
  const chunks: Buffer[] = [];
  for (const part of parts) {
    chunks.push(Buffer.from(`--${boundary}\r\n`));
    const disp = `form-data; name="${part.name}"`;
    if (part.filename !== undefined) {
      chunks.push(Buffer.from(`Content-Disposition: ${disp}; filename="${part.filename}"\r\n`));
      chunks.push(Buffer.from(`Content-Type: ${part.contentType ?? "application/octet-stream"}\r\n\r\n`));
      chunks.push(part.data ?? Buffer.alloc(0));
    } else {
      chunks.push(Buffer.from(`Content-Disposition: ${disp}\r\n\r\n`));
      chunks.push(Buffer.from(part.value ?? ""));
    }
    chunks.push(Buffer.from("\r\n"));
  }
  chunks.push(Buffer.from(`--${boundary}--\r\n`));
  return { body: Buffer.concat(chunks), contentType: `multipart/form-data; boundary=${boundary}` };
}
