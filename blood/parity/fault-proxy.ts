// Small planted-difference proxy used by the proof. It sits in front of one
// side, matches faults by scenario header/method/path, optionally edits the
// request, and optionally edits the response (status, headers, body).
import http from "node:http";

export interface FaultRule {
  id: string;
  description: string;
  match: {
    scenario?: string | string[];
    method?: string;
    path?: string; // regex string
    bodyIncludes?: string;
    occurrence?: number;
  };
  request?: {
    setBody?: string;
    replaceBody?: { from: string; to: string; all?: boolean };
    setHeader?: Record<string, string>;
    dropHeader?: string[];
    setPath?: string;
    setMethod?: string;
  };
  response?: {
    status?: number;
    setHeader?: Record<string, string>;
    dropHeader?: string[];
    replaceHeader?: { name: string; from?: string; to: string; all?: boolean };
    replaceBody?: { from: string; to: string; all?: boolean; count?: number };
    removeBody?: string;
    swapStrings?: { first: string; second: string };
    swapRegex?: { pattern: string; flags?: string; indexA: number; indexB: number };
    removeCookieAttribute?: { attribute: string };
    prependBody?: string;
    appendBody?: string;
  };
}

interface MatchState {
  matches: number;
}

export class FaultProxy {
  targetHost: string;
  targetPort: number;
  faults: FaultRule[];
  server: http.Server | null = null;
  port = 0;
  fired: any[] = [];
  private state = new Map<string, MatchState>();

  constructor(options: { targetHost: string; targetPort: number; faults: FaultRule[] }) {
    this.targetHost = options.targetHost;
    this.targetPort = options.targetPort;
    this.faults = options.faults;
  }

  async start(): Promise<void> {
    this.server = http.createServer((req, res) => {
      this.handle(req, res).catch((error) => {
        if (!res.headersSent) res.writeHead(502, { "content-type": "text/plain" });
        res.end(`proxy error: ${String(error)}`);
      });
    });
    await new Promise<void>((resolve, reject) => {
      this.server!.once("error", reject);
      this.server!.listen(0, "127.0.0.1", () => resolve());
    });
    const address = this.server.address();
    if (!address || typeof address === "string") throw new Error("proxy did not get a port");
    this.port = address.port;
  }

  async close(): Promise<void> {
    if (!this.server) return;
    const server = this.server;
    this.server = null;
    await new Promise<void>((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections?.();
    });
  }

  private matches(rule: FaultRule, req: http.IncomingMessage, path: string, body: Buffer): boolean {
    const scenario = String(req.headers["x-parity-scenario"] ?? "");
    if (rule.match.scenario) {
      const wanted = Array.isArray(rule.match.scenario) ? rule.match.scenario : [rule.match.scenario];
      if (!wanted.includes(scenario)) return false;
    }
    if (rule.match.method && rule.match.method.toUpperCase() !== (req.method ?? "GET").toUpperCase()) return false;
    if (rule.match.path && !new RegExp(rule.match.path).test(path)) return false;
    if (rule.match.bodyIncludes && !body.toString("utf8").includes(rule.match.bodyIncludes)) return false;
    const state = this.state.get(rule.id) ?? { matches: 0 };
    state.matches += 1;
    this.state.set(rule.id, state);
    if (rule.match.occurrence && state.matches !== rule.match.occurrence) return false;
    return true;
  }

  private applyRequest(rule: FaultRule, headers: Record<string, any>, path: string, body: Buffer): { path: string; body: Buffer; method?: string; changed: boolean } {
    let changed = false;
    let newPath = path;
    let newBody = body;
    let newMethod: string | undefined;
    const action = rule.request;
    if (!action) return { path: newPath, body: newBody, changed };
    if (action.setMethod) {
      newMethod = action.setMethod;
      changed = true;
    }
    if (action.setPath) {
      newPath = action.setPath;
      changed = true;
    }
    for (const name of action.dropHeader ?? []) {
      const key = name.toLowerCase();
      if (key in headers) {
        delete headers[key];
        changed = true;
      }
    }
    for (const [name, value] of Object.entries(action.setHeader ?? {})) {
      headers[name.toLowerCase()] = value;
      changed = true;
    }
    if (action.setBody !== undefined) {
      newBody = Buffer.from(action.setBody);
      changed = true;
    }
    if (action.replaceBody) {
      const text = newBody.toString("utf8");
      const replacement = action.replaceBody.all
        ? text.split(action.replaceBody.from).join(action.replaceBody.to)
        : text.replace(action.replaceBody.from, action.replaceBody.to);
      if (replacement !== text) {
        newBody = Buffer.from(replacement);
        changed = true;
      }
    }
    if (changed) {
      delete headers["content-length"];
      headers["content-length"] = String(newBody.length);
    }
    return { path: newPath, body: newBody, method: newMethod, changed };
  }

  private applyResponse(rule: FaultRule, status: number, rawHeaders: string[], body: Buffer): { status: number; rawHeaders: string[]; body: Buffer; changed: boolean } {
    const action = rule.response;
    if (!action) return { status, rawHeaders, body, changed: false };
    let changed = false;
    let newStatus = status;
    let headers = [...rawHeaders];
    let newBody = body;

    const dropHeader = (name: string) => {
      const lower = name.toLowerCase();
      const before = headers.length;
      const out: string[] = [];
      for (let i = 0; i < headers.length; i += 2) {
        if (headers[i].toLowerCase() === lower) continue;
        out.push(headers[i], headers[i + 1]);
      }
      headers = out;
      if (headers.length !== before) changed = true;
    };
    const setHeader = (name: string, value: string) => {
      const lower = name.toLowerCase();
      let found = false;
      for (let i = 0; i < headers.length; i += 2) {
        if (headers[i].toLowerCase() === lower) {
          headers[i + 1] = value;
          found = true;
          changed = true;
        }
      }
      if (!found) {
        headers.push(name, value);
        changed = true;
      }
    };
    if (action.status !== undefined) {
      newStatus = action.status;
      changed = true;
    }
    for (const name of action.dropHeader ?? []) dropHeader(name);
    for (const [name, value] of Object.entries(action.setHeader ?? {})) setHeader(name, value);
    if (action.replaceHeader) {
      const lower = action.replaceHeader.name.toLowerCase();
      for (let i = 0; i < headers.length; i += 2) {
        if (headers[i].toLowerCase() !== lower) continue;
        const old = headers[i + 1];
        const next = action.replaceHeader.from
          ? action.replaceHeader.all
            ? old.split(action.replaceHeader.from).join(action.replaceHeader.to)
            : old.replace(action.replaceHeader.from, action.replaceHeader.to)
          : action.replaceHeader.to;
        if (next !== old) {
          headers[i + 1] = next;
          changed = true;
        }
      }
    }
    if (action.removeCookieAttribute) {
      const attr = action.removeCookieAttribute.attribute.toLowerCase();
      for (let i = 0; i < headers.length; i += 2) {
        if (headers[i].toLowerCase() !== "set-cookie") continue;
        const parts = headers[i + 1].split(";");
        const kept = parts.filter((part) => !part.trim().toLowerCase().startsWith(attr));
        if (kept.length !== parts.length) {
          headers[i + 1] = kept.join(";");
          changed = true;
        }
      }
    }
    if (action.replaceBody) {
      const text = newBody.toString("utf8");
      let next = text;
      if (action.replaceBody.all) {
        next = text.split(action.replaceBody.from).join(action.replaceBody.to);
      } else {
        for (let i = 0; i < (action.replaceBody.count ?? 1); i += 1) {
          next = next.replace(action.replaceBody.from, action.replaceBody.to);
        }
      }
      if (next !== text) {
        newBody = Buffer.from(next);
        changed = true;
      }
    }
    if (action.removeBody) {
      const text = newBody.toString("utf8");
      const next = text.replace(action.removeBody, "");
      if (next !== text) {
        newBody = Buffer.from(next);
        changed = true;
      }
    }
    if (action.swapStrings) {
      const text = newBody.toString("utf8");
      const first = text.indexOf(action.swapStrings.first);
      const second = text.indexOf(action.swapStrings.second);
      if (first !== -1 && second !== -1) {
        const a = action.swapStrings.first;
        const b = action.swapStrings.second;
        // Swap via unique markers so one cannot replace the other's text.
        const tokenA = `\u0000PROXY_A_${rule.id}\u0000`;
        const tokenB = `\u0000PROXY_B_${rule.id}\u0000`;
        let next = text.split(a).join(tokenA).split(b).join(tokenB);
        next = next.split(tokenA).join(b).split(tokenB).join(a);
        newBody = Buffer.from(next);
        changed = true;
      }
    }
    if (action.swapRegex) {
      const text = newBody.toString("utf8");
      const re = new RegExp(action.swapRegex.pattern, `${action.swapRegex.flags ?? ""}g`);
      const matches = [...text.matchAll(re)];
      if (matches.length > Math.max(action.swapRegex.indexA, action.swapRegex.indexB)) {
        const a = matches[action.swapRegex.indexA];
        const b = matches[action.swapRegex.indexB];
        if (a.index !== undefined && b.index !== undefined) {
          const first = a.index <= b.index ? a : b;
          const second = a.index <= b.index ? b : a;
          const next =
            text.slice(0, first.index!) +
            second[0] +
            text.slice(first.index! + first[0].length, second.index!) +
            first[0] +
            text.slice(second.index! + second[0].length);
          newBody = Buffer.from(next);
          changed = true;
        }
      }
    }
    if (action.prependBody) {
      newBody = Buffer.concat([Buffer.from(action.prependBody), newBody]);
      changed = true;
    }
    if (action.appendBody) {
      newBody = Buffer.concat([newBody, Buffer.from(action.appendBody)]);
      changed = true;
    }
    if (changed) {
      const hasLength = headers.some((value, index) => index % 2 === 0 && value.toLowerCase() === "content-length");
      if (hasLength) {
        for (let i = 0; i < headers.length; i += 2) {
          if (headers[i].toLowerCase() === "content-length") headers[i + 1] = String(newBody.length);
        }
      }
    }
    return { status: newStatus, rawHeaders: headers, body: newBody, changed };
  }

  private async handle(req: http.IncomingMessage, res: http.ServerResponse): Promise<void> {
    const chunks: Buffer[] = [];
    for await (const chunk of req) chunks.push(chunk as Buffer);
    const originalBody = Buffer.concat(chunks);
    const pathAndQuery = req.url ?? "/";
    const method = req.method ?? "GET";
    const originalHeaders: Record<string, any> = { ...req.headers };
    // Proxy-only header is consumed here, never forwarded.
    delete originalHeaders["x-parity-scenario"];
    const headerName = "x-parity-scenario";
    const scenario = String(req.headers[headerName] ?? "");

    let forwardPath = pathAndQuery;
    let forwardMethod = method;
    let forwardBody = originalBody;
    const forwardHeaders: Record<string, any> = { ...originalHeaders };
    const matched: FaultRule[] = [];
    for (const rule of this.faults) {
      if (!this.matches(rule, req, pathAndQuery, originalBody)) continue;
      matched.push(rule);
      const applied = this.applyRequest(rule, forwardHeaders, forwardPath, forwardBody);
      if (applied.method) forwardMethod = applied.method;
      forwardPath = applied.path;
      forwardBody = applied.body;
      if (rule.request && applied.changed) {
        this.recordFired(rule, scenario, method, pathAndQuery, "request");
      }
    }

    const hasResponseAction = matched.some((rule) => !!rule.response);
    await new Promise<void>((resolve, reject) => {
      const upstream = http.request(
        {
          host: this.targetHost,
          port: this.targetPort,
          method: forwardMethod,
          path: forwardPath,
          headers: forwardHeaders,
          agent: false,
        },
        (upstreamRes) => {
          const status = upstreamRes.statusCode ?? 0;
          const rawHeaders = [...upstreamRes.rawHeaders];
          if (!hasResponseAction) {
            res.writeHead(status, rawHeaders);
            upstreamRes.pipe(res);
            upstreamRes.on("end", () => resolve());
            upstreamRes.on("error", () => resolve());
            return;
          }
          const responseChunks: Buffer[] = [];
          upstreamRes.on("data", (chunk: Buffer) => responseChunks.push(chunk));
          upstreamRes.on("end", () => {
            let body = Buffer.concat(responseChunks);
            let outStatus = status;
            let outHeaders = rawHeaders;
            for (const rule of matched) {
              if (!rule.response) continue;
              const applied = this.applyResponse(rule, outStatus, outHeaders, body);
              if (applied.changed) {
                this.recordFired(rule, scenario, method, pathAndQuery, "response");
                outStatus = applied.status;
                outHeaders = applied.rawHeaders;
                body = applied.body;
              }
            }
            res.writeHead(outStatus, outHeaders);
            res.end(body);
            resolve();
          });
          upstreamRes.on("error", reject);
        },
      );
      upstream.on("error", reject);
      if (forwardBody.length > 0) upstream.write(forwardBody);
      upstream.end();
    }).catch((error) => {
      if (!res.headersSent) res.writeHead(502, { "content-type": "text/plain" });
      res.end(`proxy upstream error: ${String(error)}`);
    });
  }

  private recordFired(rule: FaultRule, scenario: string, method: string, path: string, phase: string) {
    if (this.fired.some((entry) => entry.id === rule.id)) {
      // Still count repeat applications but only list the rule once.
      const entry = this.fired.find((item) => item.id === rule.id);
      entry.applications += 1;
      return;
    }
    this.fired.push({
      id: rule.id,
      description: rule.description,
      scenario,
      method,
      path,
      phase,
      applications: 1,
    });
  }
}
