// Fixed-answer stand-in services for the parity harness. One container runs
// per side on its own internal network, so its request log belongs to that
// side. Ports:
//   8080  EmbeddingGemma sidecar (llama.cpp /v1/embeddings)
//   8081  OpenAI-compatible endpoint (/v1/chat/completions, /v1/models)
//   8082  Resend API (RESEND_BASE_URL points here)
//   8083  Cloud hub (/v1/...)
//   443   TLS hosts for Node sign-in helpers and web search (auth.openai.com,
//         platform.claude.com, search APIs); the server trusts certs/ca.pem
//         through NODE_EXTRA_CA_CERTS and /etc/hosts maps the names here.
//   8099  Harness control (reset, log).
import http from "node:http";
import https from "node:https";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";

interface LogEntry {
  server: string;
  method: string;
  url: string;
  headers: [string, string][];
  body: string; // base64
}

let log: LogEntry[] = [];
let seq = 0;

interface CloudAccount {
  token: string;
  email: string;
  key: unknown;
  hasPassphrase: boolean;
  devices: { name: string; lastSeenAt: string; current: boolean }[];
  docs: Map<string, { kind: string; rev: number; doc: unknown }>;
  nextRev: number;
  blobs: Map<string, Buffer>;
  deleted: boolean;
}
let cloud = new Map<string, CloudAccount>();
let cloudByToken = new Map<string, CloudAccount>();
/** Ports whose answers wait until a scenario releases them. */
let held = new Map<string, (() => void)[]>();
/** What the next answers look like; scenarios change it with `stubSet`.
 * chat: "plain", "proposal", "search"; fail: port -> status to answer. */
let mode: { chat: string; fail: Record<string, number> } = { chat: "plain", fail: {} };

function resetState() {
  log = [];
  seq = 0;
  cloud = new Map();
  cloudByToken = new Map();
  for (const waiting of held.values()) for (const go of waiting) go();
  held = new Map();
  mode = { chat: "plain", fail: {} };
}

function answered(server: string): Promise<void> {
  const waiting = held.get(server);
  return waiting ? new Promise((resolve) => waiting.push(resolve)) : Promise.resolve();
}

function tamper(change: any) {
  const entries = log.filter((entry) => entry.server === change.server);
  const entry = entries[change.index ?? entries.length - 1];
  if (!entry) throw new Error(`no request of ${change.server} to tamper with`);
  const at = log.indexOf(entry);
  if (change.repeat) log.splice(at, 0, structuredClone(entry));
  if (change.remove) log.splice(at, 1);
  if (change.header) entry.headers = entry.headers.map(([k, v]) => [k, k.toLowerCase() === change.header[0] ? change.header[1] : v]);
  if (change.dropHeader) entry.headers = entry.headers.filter(([k]) => k.toLowerCase() !== change.dropHeader);
  if (change.replace) {
    const before = Buffer.from(entry.body, "base64").toString("utf8");
    const after = before.replace(change.replace[0], change.replace[1]);
    if (before === after) throw new Error("tamper changed nothing");
    entry.body = Buffer.from(after).toString("base64");
    entry.headers = entry.headers.map(([k, v]) => [k, k.toLowerCase() === "content-length" ? String(Buffer.byteLength(after)) : v]);
  }
}

function record(server: string, req: http.IncomingMessage, body: Buffer) {
  const headers: [string, string][] = [];
  for (let i = 0; i < req.rawHeaders.length; i += 2) {
    headers.push([req.rawHeaders[i], req.rawHeaders[i + 1]]);
  }
  log.push({
    server,
    method: req.method ?? "GET",
    url: req.url ?? "/",
    headers,
    body: body.toString("base64"),
  });
  seq += 1;
}

function readBody(req: http.IncomingMessage): Promise<Buffer> {
  return new Promise((resolve) => {
    const chunks: Buffer[] = [];
    req.on("data", (chunk: Buffer) => chunks.push(chunk));
    req.on("end", () => resolve(Buffer.concat(chunks)));
    req.on("error", () => resolve(Buffer.concat(chunks)));
  });
}

function json(res: http.ServerResponse, status: number, value: unknown) {
  const text = JSON.stringify(value);
  res.writeHead(status, {
    "content-type": "application/json",
    "content-length": Buffer.byteLength(text),
  });
  res.end(text);
}

function send(res: http.ServerResponse, status: number, body: string, type = "text/plain") {
  res.writeHead(status, { "content-type": type, "content-length": Buffer.byteLength(body) });
  res.end(body);
}

function sha(text: string | Buffer): Buffer {
  return createHash("sha256").update(text).digest();
}

function embeddingFor(item: unknown): number[] {
  const text = typeof item === "string" ? item : JSON.stringify(item);
  const hash = sha(text);
  const vector: number[] = new Array(768);
  let norm = 0;
  for (let i = 0; i < 768; i += 1) {
    const value = ((hash[i % hash.length] / 255) * 2 - 1) + ((i % 7) - 3) * 0.01;
    vector[i] = value;
    norm += value * value;
  }
  norm = Math.sqrt(norm) || 1;
  return vector.map((v) => Number((v / norm).toFixed(8)));
}

const RECIPE_REPLY = {
  recipe: {
    title: "Stub Toast",
    plateName: "Toast",
    description: "Toasted bread with butter.",
    prepMinutes: 2,
    cookMinutes: 3,
    servings: 2,
    servingChoices: [1, 2, 4],
    ingredients: [
      { name: "bread", quantity: "2", unit: "slices", optional: false },
      { name: "butter", quantity: "1", unit: "tbsp", optional: false },
    ],
    steps: [
      {
        text: "Toast the bread.",
        chartLabel: "Toast bread",
        timerSeconds: 120,
        ingredientUses: [
          { ingredient: 0, amount: "2 slices" },
          { ingredient: 1, amount: "1 tbsp" },
        ],
        inputSteps: [],
      },
      {
        text: "Butter and serve.",
        chartLabel: "Butter and serve",
        timerSeconds: 0,
        ingredientUses: [],
        inputSteps: [0],
      },
    ],
  },
  sources: [],
};

const CLEAN_REPLY = {
  recipeEvidence: {
    title: "Stub Toast",
    servings: "2",
    ingredients: ["2 slices bread", "1 tbsp butter"],
    steps: ["Toast the bread.", "Butter and serve."],
  },
};

function modelText(request: Record<string, unknown>): string {
  const raw = JSON.stringify(request).toLowerCase();
  if (raw.includes("recipe-evidence cleaning filter")) {
    return JSON.stringify(CLEAN_REPLY);
  }
  if (raw.includes("return only one json object with this shape")) {
    return JSON.stringify(RECIPE_REPLY);
  }
  if (raw.includes("cooking assistant inside a recipe app")) {
    return JSON.stringify({ reply: "Stub answer: toast it.", label: "" });
  }
  if (raw.includes("recipeevidence") || raw.includes("cleaned evidence") || raw.includes("video cleaner")) {
    return JSON.stringify(CLEAN_REPLY);
  }
  return JSON.stringify(RECIPE_REPLY);
}

function openAiModels(): unknown {
  return {
    object: "list",
    data: [
      { id: "stub-model-2", object: "model", created: 1700000002, owned_by: "stub" },
      { id: "stub-model-1", object: "model", created: 1700000001, owned_by: "stub" },
    ],
  };
}

const WEB_SOURCES = [{ title: "Stub Toast Guide", url: "https://stub.example/toast" }];

/** The recipe as a provider with its own web search returns it. */
const GROUNDED_REPLY = { ...RECIPE_REPLY, sources: WEB_SOURCES };

/** The chat's tool calls, by how many tool results came back so far. */
function chatTools(body: Record<string, any>): { name: string; arguments: unknown }[] | null {
  if (!Array.isArray(body.tools) || !body.tools.some((t: any) => (t.function?.name ?? t.name) === "answer")) return null;
  const done = (body.messages ?? []).filter((m: any) => m.role === "tool").length;
  if (mode.chat === "proposal") {
    if (done === 0) return [{ name: "change_details", arguments: { title: "Salted Stub Toast" } }];
    if (done === 1) return [{ name: "add_ingredient", arguments: { name: "flaky salt", quantity: "1", unit: "pinch" } }];
    return [{ name: "answer", arguments: { reply: "I added a pinch of salt.", label: "Salted" } }];
  }
  if (mode.chat === "search") {
    if (done === 0) return [{ name: "search_web", arguments: { query: "toast butter" } }];
    return [{ name: "answer", arguments: { reply: "Pages agree: butter it hot.", sources: WEB_SOURCES } }];
  }
  return null;
}

function chatCompletionText(body: Record<string, unknown>): string {
  return modelText(body);
}

function handleOpenAi(req: http.IncomingMessage, res: http.ServerResponse, body: Buffer) {
  const url = new URL(req.url ?? "/", "http://stub");
  if (req.method === "GET" && /\/models$/i.test(url.pathname)) {
    return json(res, 200, openAiModels());
  }
  if (req.method === "POST" && /\/chat\/completions$/i.test(url.pathname)) {
    let parsed: Record<string, unknown> = {};
    try {
      parsed = JSON.parse(body.toString("utf8"));
    } catch {
      return json(res, 400, { error: { message: "invalid JSON" } });
    }
    const text = chatCompletionText(parsed);
    const model = typeof parsed.model === "string" ? parsed.model : "stub-model";
    const calls = chatTools(parsed);
    const streaming = parsed.stream === true;
    if (calls && streaming) {
      const part = (delta: unknown, finish: string | null) =>
        `data: ${JSON.stringify({ id: "chatcmpl-stub", object: "chat.completion.chunk", created: 1700000000, model, choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;
      return send(res, 200,
        part({ role: "assistant", tool_calls: calls.map((c, index) => ({ index, id: `call_${index}_${c.name}`, type: "function", function: { name: c.name, arguments: JSON.stringify(c.arguments) } })) }, null) +
        part({}, "tool_calls") + "data: [DONE]\n\n", "text/event-stream");
    }
    if (!streaming) {
      const toolCalls = calls?.map((c, index) => ({ id: `call_${index}_${c.name}`, type: "function", function: { name: c.name, arguments: JSON.stringify(c.arguments) } }));
      return json(res, 200, {
        id: "chatcmpl-stub",
        object: "chat.completion",
        created: 1700000000,
        model,
        choices: [{ index: 0, message: { role: "assistant", content: calls ? null : text, ...(toolCalls ? { tool_calls: toolCalls } : {}) }, finish_reason: calls ? "tool_calls" : "stop" }],
        usage: { prompt_tokens: 10, completion_tokens: 20, total_tokens: 30 },
      });
    }
    const chunk = (delta: unknown, finish: string | null, usage?: unknown) =>
      `data: ${JSON.stringify({
        id: "chatcmpl-stub",
        object: "chat.completion.chunk",
        created: 1700000000,
        model,
        choices: [{ index: 0, delta, finish_reason: finish }],
        ...(usage ? { usage } : {}),
      })}\n\n`;
    const stream =
      chunk({ role: "assistant", content: text }, null) +
      chunk({}, "stop", { prompt_tokens: 10, completion_tokens: 20, total_tokens: 30 }) +
      "data: [DONE]\n\n";
    return send(res, 200, stream, "text/event-stream");
  }
  if (req.method === "POST" && /\/responses$/i.test(url.pathname)) {
    let parsed: Record<string, unknown> = {};
    try {
      parsed = JSON.parse(body.toString("utf8"));
    } catch {
      return json(res, 400, { error: { message: "invalid JSON" } });
    }
    const searching = JSON.stringify(parsed.tools ?? []).includes("web_search");
    const text = searching ? JSON.stringify(GROUNDED_REPLY) : modelText(parsed);
    const model = typeof parsed.model === "string" ? parsed.model : "stub-model";
    const responseBody = {
      id: "resp_stub",
      object: "response",
      created_at: 1700000000,
      status: "completed",
      model,
      output: [
        ...(searching ? [{ type: "web_search_call", id: "ws_stub", status: "completed", action: { type: "search", query: "toast", sources: WEB_SOURCES } }] : []),
        {
          type: "message",
          id: "msg_stub",
          role: "assistant",
          status: "completed",
          content: [{ type: "output_text", text, annotations: [] }],
        },
      ],
      usage: { input_tokens: 10, output_tokens: 20, total_tokens: 30 },
    };
    if (parsed.stream === true) {
      const stream =
        `event: response.created\ndata: ${JSON.stringify({ type: "response.created", response: { ...responseBody, status: "in_progress", output: [] } })}\n\n` +
        `event: response.output_text.delta\ndata: ${JSON.stringify({ type: "response.output_text.delta", item_id: "msg_stub", output_index: 0, content_index: 0, delta: text })}\n\n` +
        `event: response.completed\ndata: ${JSON.stringify({ type: "response.completed", response: responseBody })}\n\n`;
      return send(res, 200, stream, "text/event-stream");
    }
    return json(res, 200, responseBody);
  }
  return json(res, 404, { error: { message: "stub: not found" } });
}

function cloudToken(email: string, code: string): string {
  return "stub-cloud-" + sha(`token:${email}:${code}`).toString("hex").slice(0, 24);
}

function cloudAuth(req: http.IncomingMessage): CloudAccount | null {
  const header = req.headers.authorization;
  if (typeof header !== "string") return null;
  const match = /^Bearer (.+)$/i.exec(header);
  if (!match) return null;
  return cloudByToken.get(match[1]) ?? null;
}

function cloudAccountJson(account: CloudAccount) {
  return {
    devices: account.devices.length,
    hasPassphrase: account.hasPassphrase,
    notice: null as string | null,
  };
}

function handleCloud(req: http.IncomingMessage, res: http.ServerResponse, body: Buffer) {
  const url = new URL(req.url ?? "/", "http://stub");
  const path = url.pathname;
  const method = req.method ?? "GET";
  let parsed: Record<string, unknown> = {};
  if (body.length > 0) {
    try {
      parsed = JSON.parse(body.toString("utf8"));
    } catch {
      parsed = {};
    }
  }
  if (method === "POST" && path === "/v1/auth/start") {
    return json(res, 200, { ok: true });
  }
  if (method === "POST" && path === "/v1/auth/verify") {
    const email = typeof parsed.email === "string" ? parsed.email.trim().toLowerCase() : "";
    const code = typeof parsed.code === "string" ? parsed.code.trim() : "";
    const deviceName = typeof parsed.deviceName === "string" ? parsed.deviceName : "Device";
    if (!email || code !== "123456") {
      return json(res, 401, { code: "bad_code", message: "That code is not valid or has expired." });
    }
    let account = cloud.get(email);
    const isNew = !account;
    if (!account) {
      const token = cloudToken(email, code);
      account = {
        token,
        email,
        key: null,
        hasPassphrase: false,
        devices: [{ name: deviceName, lastSeenAt: "2026-12-24T12:00:00+00:00", current: true }],
        docs: new Map(),
        nextRev: 1,
        blobs: new Map(),
        deleted: false,
      };
      cloud.set(email, account);
      cloudByToken.set(token, account);
    }
    return json(res, 200, { token: account.token, isNew });
  }

  // Everything below needs a valid bearer token.
  const account = cloudAuth(req);
  if (!account) {
    return json(res, 401, { code: "unauthorized", message: "Sign in again." });
  }
  if (method === "GET" && path === "/v1/account") {
    return json(res, 200, cloudAccountJson(account));
  }
  if (method === "GET" && path === "/v1/key") {
    return json(res, 200, { wrapped: account.key });
  }
  if (method === "PUT" && path === "/v1/key") {
    account.key = parsed.wrapped ?? null;
    account.hasPassphrase = account.key !== null;
    return json(res, 200, {});
  }
  if (method === "GET" && path === "/v1/devices") {
    const devices = account.devices.map((d, i) => ({ ...d, current: i === 0 }));
    return json(res, 200, { devices });
  }
  if (method === "DELETE" && (path === "/v1/device" || path === "/v1/account")) {
    if (path === "/v1/account") {
      account.deleted = true;
      cloudByToken.delete(account.token);
    }
    return json(res, 200, {});
  }
  if (method === "GET" && path === "/v1/changes") {
    const since = Number(url.searchParams.get("since") ?? "0") || 0;
    const docs = [...account.docs.values()]
      .filter((d) => d.rev > since)
      .sort((a, b) => a.rev - b.rev)
      .map((d) => d.doc);
    const next = docs.length > 0 ? Math.max(...account.docs.values().map((d) => d.rev), since) : since;
    return json(res, 200, { docs, next, more: false, reset: false });
  }
  if (method === "POST" && path === "/v1/push") {
    const docs = Array.isArray(parsed.docs) ? parsed.docs : [];
    const revs: Record<string, number> = {};
    for (const item of docs) {
      const doc = item as Record<string, unknown>;
      const id = typeof doc.id === "string" ? doc.id : `doc-${account.nextRev}`;
      if (doc.deleted === true) {
        const existing = account.docs.get(id);
        if (existing) {
          account.docs.delete(id);
          revs[id] = account.nextRev;
          account.nextRev += 1;
        }
      } else {
        // Store a normalized view for the fake cloud hub; tests that push
        // docs avoid comparing random encryption nonces by masking below.
        const rev = account.nextRev;
        account.nextRev += 1;
        const stored = { ...doc, rev };
        account.docs.set(id, { kind: String(doc.kind ?? ""), rev, doc: stored });
        revs[id] = rev;
      }
    }
    return json(res, 200, { revs, next: account.nextRev - 1 });
  }
  const blobMatch = /^\/v1\/blobs\/([0-9a-f]+)$/.exec(path);
  if (blobMatch) {
    const id = blobMatch[1];
    if (method === "HEAD") {
      res.writeHead(account.blobs.has(id) ? 200 : 404);
      return res.end();
    }
    if (method === "GET") {
      const bytes = account.blobs.get(id);
      if (!bytes) return json(res, 404, { code: "not_found", message: "No such blob." });
      res.writeHead(200, { "content-type": "application/octet-stream", "content-length": bytes.length });
      return res.end(bytes);
    }
    if (method === "PUT") {
      account.blobs.set(id, Buffer.from(body));
      return json(res, 200, {});
    }
  }
  return json(res, 404, { code: "not_found", message: "stub: not found" });
}

function handleTls(req: http.IncomingMessage, res: http.ServerResponse, body: Buffer) {
  const host = String(req.headers.host ?? "").split(":")[0].toLowerCase();
  const url = new URL(req.url ?? "/", "https://stub");
  const path = url.pathname;
  if (host === "auth.openai.com") {
    if (path === "/api/accounts/deviceauth/usercode") {
      return json(res, 200, { device_auth_id: "stub-device-auth", user_code: "STUB-CODE", interval: 1 });
    }
    if (path === "/api/accounts/deviceauth/token") {
      return json(res, 200, { authorization_code: "stub-auth-code", code_verifier: "stub-verifier" });
    }
    if (path === "/oauth/token") {
      const header = Buffer.from(JSON.stringify({ alg: "none", typ: "JWT" })).toString("base64url");
      const payload = Buffer.from(JSON.stringify({
        "https://api.openai.com/auth": { chatgpt_account_id: "stub-account" },
        exp: 4102444800,
      })).toString("base64url");
      return json(res, 200, {
        access_token: `${header}.${payload}.stub`,
        refresh_token: "stub-codex-refresh",
        expires_in: 3600,
      });
    }
  }
  if (host === "api.openai.com") return handleOpenAi(req, res, body);
  if (host === "api.anthropic.com") {
    if (path === "/v1/models") return json(res, 200, { data: [{ id: "claude-stub-2" }, { id: "claude-stub-1" }], has_more: false });
    if (path === "/v1/messages") {
      const parsed = JSON.parse(body.toString("utf8"));
      const searching = JSON.stringify(parsed.tools ?? []).includes("web_search");
      return json(res, 200, {
        id: "msg_stub", type: "message", role: "assistant", model: parsed.model, stop_reason: "end_turn",
        content: [
          ...(searching ? [{ type: "web_search_tool_result", tool_use_id: "srv_1", content: WEB_SOURCES.map((s) => ({ type: "web_search_result", ...s })) }] : []),
          { type: "text", text: searching ? JSON.stringify(GROUNDED_REPLY) : modelText(parsed) },
        ],
        usage: { input_tokens: 10, output_tokens: 20 },
      });
    }
  }
  if (host === "platform.claude.com" || host === "claude.ai") {
    if (path.endsWith("/oauth/token")) {
      return json(res, 200, {
        access_token: "stub-claude-access",
        refresh_token: "stub-claude-refresh",
        expires_in: 3600,
      });
    }
  }
  if (host === "api.search.brave.com") {
    return json(res, 200, {
      web: {
        results: [
          { title: "Stub Toast Guide", url: "https://stub.example/toast", description: "Toast needs butter." },
        ],
      },
    });
  }
  if (host === "api.exa.ai") {
    return json(res, 200, {
      results: [
        { title: "Stub Toast Guide", url: "https://stub.example/toast", highlights: ["Toast needs butter."] },
      ],
    });
  }
  if (host === "api.tavily.com") {
    return json(res, 200, {
      results: [
        { title: "Stub Toast Guide", url: "https://stub.example/toast", content: "Toast needs butter." },
      ],
    });
  }
  return json(res, 404, { error: { message: `stub tls ${host} ${path}` } });
}

function serve(port: number, handler: (req: http.IncomingMessage, res: http.ServerResponse, body: Buffer) => void, logRequests = true) {
  const server = http.createServer(async (req, res) => {
    const body = await readBody(req);
    if (logRequests) {
      record(`http:${port}`, req, body);
      await answered(`http:${port}`);
      const status = mode.fail[`http:${port}`];
      if (status) return json(res, status, { error: { message: "stub: planned failure" }, code: "planned", message: "Planned failure." });
    }
    try {
      handler(req, res, body);
    } catch (error) {
      json(res, 500, { error: String(error) });
    }
  });
  server.listen(port, "0.0.0.0");
}

serve(8080, (req, res, body) => {
  const url = new URL(req.url ?? "/", "http://stub");
  if (req.method === "POST" && url.pathname === "/v1/embeddings") {
    let parsed: { input?: unknown[] } = {};
    try {
      parsed = JSON.parse(body.toString("utf8"));
    } catch {
      return json(res, 400, { error: "invalid JSON" });
    }
    const inputs = Array.isArray(parsed.input) ? parsed.input : [];
    return json(res, 200, {
      object: "list",
      model: "embeddinggemma-2-stub",
      data: inputs.map((item, index) => ({
        object: "embedding",
        index,
        embedding: embeddingFor(item),
      })),
      usage: { prompt_tokens: inputs.length, total_tokens: inputs.length },
    });
  }
  return json(res, 404, { error: "stub: not found" });
});

serve(8081, (req, res, body) => {
  try {
    handleOpenAi(req, res, body);
  } catch (error) {
    json(res, 500, { error: String(error) });
  }
});

serve(8082, (req, res, body) => {
  const url = new URL(req.url ?? "/", "http://stub");
  if (req.method === "POST" && url.pathname === "/emails") {
    return json(res, 200, { id: "00000000-0000-0000-0000-000000000001" });
  }
  return json(res, 404, { error: "stub: not found" });
});

serve(8083, (req, res, body) => {
  try {
    handleCloud(req, res, body);
  } catch (error) {
    json(res, 500, { error: String(error) });
  }
});

serve(8099, (req, res, body) => {
  const url = new URL(req.url ?? "/", "http://stub");
  if (req.method === "POST" && url.pathname === "/__reset") {
    resetState();
    return json(res, 200, { ok: true });
  }
  if (req.method === "POST" && url.pathname.startsWith("/__")) {
    const value = body.length > 0 ? JSON.parse(body.toString("utf8")) : {};
    const action = url.pathname.slice(3);
    if (action === "hold") held.set(value.server, held.get(value.server) ?? []);
    else if (action === "release") {
      const waiting = held.get(value.server) ?? [];
      held.delete(value.server);
      for (const go of waiting) go();
    } else if (action === "set") mode = { ...mode, ...value };
    else if (action === "tamper") tamper(value);
    else if (action === "export") {
      return json(res, 200, { mode, accounts: [...cloud].map(([email, a]) => [email, { ...a, docs: [...a.docs], blobs: [...a.blobs].map(([id, b]) => [id, b.toString("base64")]) }]) });
    } else if (action === "import") {
      cloud = new Map(value.accounts.map(([email, a]: [string, any]) => [email, {
        ...a, docs: new Map(a.docs), blobs: new Map(a.blobs.map(([id, b]: [string, string]) => [id, Buffer.from(b, "base64")])),
      }]));
      cloudByToken = new Map([...cloud.values()].filter((a) => !a.deleted).map((a) => [a.token, a]));
      mode = value.mode;
    } else return json(res, 404, { error: "no such control" });
    return json(res, 200, { ok: true });
  }
  if (req.method === "GET" && url.pathname === "/__log") {
    return json(res, 200, { entries: log });
  }
  if (req.method === "GET" && url.pathname === "/__state") {
    return json(res, 200, {
      accounts: [...cloud.values()].map((a) => ({
        email: a.email,
        token: a.token,
        key: a.key,
        hasPassphrase: a.hasPassphrase,
        deleted: a.deleted,
        docs: [...a.docs.values()],
      })),
    });
  }
  return json(res, 404, { error: "stub: not found" });
}, false);

const key = readFileSync("/parity-certs/server.key");
const cert = readFileSync("/parity-certs/server.pem");
const tls = https.createServer({ key, cert }, async (req, res) => {
  const body = await readBody(req);
  record("https:443", req, body);
  await answered("https:443");
  if (mode.fail["https:443"]) return json(res, mode.fail["https:443"], { error: { message: "stub: planned failure" } });
  try {
    handleTls(req, res, body);
  } catch (error) {
    json(res, 500, { error: String(error) });
  }
});
tls.listen(443, "0.0.0.0");
