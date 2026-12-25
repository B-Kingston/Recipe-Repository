// Builds the parity fixture database by running the Rust server and driving
// it over HTTP. Never touches real data: a fresh temporary database on an
// internal Docker network, synthetic accounts and recipes only.
//
// Run with:
//   node blood/parity/seed.ts [--image rr-parity-rust] [--force]
import { cpSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";
import {
  CookieJar,
  formEncode,
  multipartBody,
  request,
  type HttpResponse,
} from "./http-client.ts";
import { HERE, Lab, MANIFEST, SEED_DB, sleep } from "./lab.ts";

const SAMPLE_JPEG = path.join(HERE, "sample.jpg");

function arg(name: string, fallback: string): string {
  const index = process.argv.indexOf(name);
  return index === -1 ? fallback : (process.argv[index + 1] ?? fallback);
}

class Client {
  base: string;
  jar: CookieJar;
  constructor(base: string, jar = new CookieJar()) {
    this.base = base;
    this.jar = jar;
  }
  async req(
    method: string,
    pathname: string,
    opts: { form?: Record<string, string>; json?: unknown; multipart?: { boundary?: string; parts: any[] }; headers?: Record<string, string>; body?: Buffer | string } = {},
  ): Promise<HttpResponse> {
    const headers: Record<string, string> = { ...(opts.headers ?? {}) };
    let body: Buffer | string | undefined = opts.body;
    if (opts.form) {
      headers["content-type"] = "application/x-www-form-urlencoded";
      body = formEncode(opts.form);
    } else if (opts.json !== undefined) {
      headers["content-type"] = "application/json";
      headers["accept"] = "application/json";
      body = JSON.stringify(opts.json);
    } else if (opts.multipart) {
      const mp = multipartBody(opts.multipart.parts, opts.multipart.boundary);
      headers["content-type"] = mp.contentType;
      body = mp.body;
    }
    const cookie = this.jar.headerFor(pathname);
    if (cookie) headers["cookie"] = cookie;
    const url = new URL(this.base);
    const response = await request(url.hostname, Number(url.port), pathname, {
      method,
      headers,
      body,
      timeoutMs: 60_000,
    });
    this.jar.ingest(response.headers);
    return response;
  }
  header(response: HttpResponse, name: string): string {
    const found = response.headers.find(([key]) => key.toLowerCase() === name.toLowerCase());
    return found?.[1] ?? "";
  }
  async get(pathname: string) {
    return this.req("GET", pathname);
  }
  async postForm(pathname: string, form: Record<string, string>, headers?: Record<string, string>) {
    return this.req("POST", pathname, { form, headers });
  }
}

function expectStatus(response: HttpResponse, allowed: number | number[], context: string) {
  const values = Array.isArray(allowed) ? allowed : [allowed];
  if (!values.includes(response.status)) {
    throw new Error(
      `${context}: expected ${values.join("/")} got ${response.status} ${response.body.toString("utf8").slice(0, 300)}`,
    );
  }
}

function location(response: HttpResponse): string {
  const header = response.headers.find(([name]) => name.toLowerCase() === "location");
  return header?.[1] ?? "";
}

function dbPath(lab: Lab): string {
  return path.join(lab.sides.get("a")!.dataDir!, "recipes.sqlite3");
}

function queryAll<T = any>(file: string, sql: string, ...params: any[]): T[] {
  const db = new DatabaseSync(file, { readOnly: false });
  try {
    db.exec("PRAGMA query_only = ON");
    return db.prepare(sql).all(...params) as T[];
  } finally {
    db.close();
  }
}

function queryOne<T = any>(file: string, sql: string, ...params: any[]): T | undefined {
  return queryAll<T>(file, sql, ...params)[0];
}

async function waitFor<T>(label: string, fn: () => Promise<T | undefined | false>, timeoutMs = 10_000): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  let last: unknown;
  while (Date.now() < deadline) {
    try {
      const value = await fn();
      if (value) return value;
    } catch (error) {
      last = error;
    }
    await sleep(75);
  }
  throw new Error(`timed out waiting for ${label}${last ? `: ${last}` : ""}`);
}

function mailLink(lab: Lab, pattern: RegExp): string {
  const log = (lab as any).stubLogCache?.a ?? [];
  for (const entry of [...log].reverse()) {
    if (entry.server !== "http:8082" || !entry.url.startsWith("/emails")) continue;
    const body = Buffer.from(entry.body, "base64").toString("utf8");
    let text = body;
    try {
      const parsed = JSON.parse(body);
      text = `${parsed.text ?? ""}\n${parsed.html ?? ""}\n${body}`;
    } catch {}
    const match = pattern.exec(text);
    if (match) return match[1];
  }
  return "";
}

async function stubMailLink(lab: Lab, pattern: RegExp): Promise<string> {
  return waitFor("mail token", async () => {
    const entries = await lab.stubLog("a");
    for (const entry of [...entries].reverse()) {
      if (entry.server !== "http:8082" || !entry.url.startsWith("/emails")) continue;
      const raw = Buffer.from(entry.body, "base64").toString("utf8");
      let text = raw;
      try {
        const parsed = JSON.parse(raw);
        text = `${parsed.text ?? ""}\n${parsed.html ?? ""}\n${raw}`;
      } catch {}
      const match = pattern.exec(text);
      if (match) return match[1];
    }
    return undefined;
  });
}

async function main() {
  const image = arg("--image", "rr-parity-rust");
  const lab = new Lab({ sides: ["a"] });
  let cleanupNeeded = true;
  const cleanup = async () => {
    if (!cleanupNeeded) return;
    cleanupNeeded = false;
    await lab.cleanup();
  };
  process.on("SIGINT", async () => {
    await cleanup();
    process.exit(130);
  });
  try {
    await lab.init([image]);
    lab.cleanOnSignal();
    const handle = lab.sides.get("a")!;
    const dataDir = path.join(lab.root, "seeddata");
    await lab.startServer("a", image, dataDir, "seed", { fresh: true, now: "2026-12-24 11:00:00" });
    const base = `http://${handle.serverIp}:3000`;
    const db = dbPath(lab);
    const admin = new Client(base); // alice
    const bob = new Client(base);
    const carol = new Client(base);
    const alicePass = "alice-pass-1234";
    const bobPass = "bob-pass-1234";
    const carolPass = "carol-pass-1234";

    // --- first account and AI endpoint ---
    let response = await admin.postForm("/setup", {
      username: "alice",
      password: alicePass,
      confirm_password: alicePass,
    });
    expectStatus(response, 303, "setup alice");
    expectStatus(await admin.postForm("/onboarding/complete", {}), 303, "complete onboarding");
    response = await admin.postForm("/settings/endpoints", {
      provider: "custom-openai",
      base_url: "http://stubs:8081/v1",
      api_key: "stub-key",
      model: "stub-model",
    });
    expectStatus(response, 303, "add endpoint");
    const aliceId = queryOne<{ id: string }>(db, "SELECT id FROM users WHERE username = 'alice'")!.id;

    // --- Bob and Carol via the account menu ---
    response = await admin.postForm("/accounts/new", {
      username: "bob",
      password: bobPass,
      confirm_password: bobPass,
    });
    expectStatus(response, 303, "create bob");
    const bobId = queryOne<{ id: string }>(db, "SELECT id FROM users WHERE username = 'bob'")!.id;
    expectStatus(await admin.postForm("/accounts/switch", { user_id: aliceId }), 303, "switch back alice");
    response = await admin.postForm("/accounts/new", {
      username: "carol",
      password: carolPass,
      confirm_password: carolPass,
    });
    expectStatus(response, 303, "create carol");
    const carolId = queryOne<{ id: string }>(db, "SELECT id FROM users WHERE username = 'carol'")!.id;
    expectStatus(await admin.postForm("/accounts/switch", { user_id: aliceId }), 303, "switch back alice again");

    for (const [client, username, password] of [
      [bob, "bob", bobPass],
      [carol, "carol", carolPass],
    ] as const) {
      const login = await client.postForm("/login", { username, password, next: "/" });
      expectStatus(login, 303, `login ${username}`);
      // fresh logins have no endpoint; mark the guided setup answered so
      // pages show the library, matching what the invitations would do.
      // Bob and Carol were created at onboarding-completed state? accounts/new
      // does not set it, so clear the guide through the API.
      await client.postForm("/onboarding/complete", {});
    }
    // Bob/carol sessions may have landed on /onboarding; setting complete
    // leaves ai_onboarding=completed for them (same setting as a page visit).
    for (const id of [bobId, carolId]) {
      queryOne(db, "SELECT 1");
      void id;
    }

    // --- Alice generates one recipe and applies it, leaves another draft ---
    response = await admin.postForm("/ai/generate", { prompt: "Toasted bread with butter" });
    expectStatus(response, 303, "generate alice draft");
    const appliedDraft = /^\/ai\/drafts\/([0-9a-f-]+)$/.exec(location(response))?.[1];
    if (!appliedDraft) throw new Error(`no draft location: ${location(response)}`);
    response = await admin.postForm(`/ai/drafts/${appliedDraft}/apply`, { thumbnail: "" });
    expectStatus(response, 303, "apply alice draft");
    const aliceRecipeId = /^\/recipes\/([0-9a-f-]+)$/.exec(location(response))?.[1];
    if (!aliceRecipeId) throw new Error(`no recipe location: ${location(response)}`);

    response = await admin.postForm("/ai/generate", { prompt: "A second toast idea to keep as a draft" });
    expectStatus(response, 303, "generate alice draft 2");
    const aliceDraftId = /^\/ai\/drafts\/([0-9a-f-]+)$/.exec(location(response))?.[1];
    if (!aliceDraftId) throw new Error(`no second draft location: ${location(response)}`);

    // Photo upload on the dish (ffmpeg normalises it).
    const sample = readFileSync(SAMPLE_JPEG);
    response = await admin.req("POST", `/recipes/${aliceRecipeId}/thumbnail/upload`, {
      multipart: { parts: [{ name: "image", filename: "sample.jpg", contentType: "image/jpeg", data: sample }] },
    });
    expectStatus(response, 303, "upload dish photo");

    // Edit the recipe: creates version 2.
    response = await admin.postForm(`/recipes/${aliceRecipeId}`, {
      title: "Stub Toast Deluxe",
      plate_name: "Toast",
      description: "Toasted bread with butter and a pinch of salt.",
      servings: "2",
      prep_minutes: "2",
      cook_minutes: "3",
    });
    expectStatus(response, 303, "update recipe");

    // Notes: one with photo about the current version, one text-only.
    response = await admin.req("POST", `/recipes/${aliceRecipeId}/notes`, {
      multipart: {
        parts: [
          { name: "body", value: "Used less salt on the second slice." },
          { name: "about", value: "current" },
          { name: "back", value: `/recipes/${aliceRecipeId}` },
          { name: "photo", filename: "note.jpg", contentType: "image/jpeg", data: sample },
        ],
      },
    });
    expectStatus(response, 303, "add photo note");
    response = await admin.req("POST", `/recipes/${aliceRecipeId}/notes`, {
      multipart: {
        parts: [
          { name: "body", value: "Second note without a photo." },
          { name: "about", value: "" },
          { name: "back", value: `/recipes/${aliceRecipeId}` },
        ],
      },
    });
    expectStatus(response, 303, "add text note");

    // Chat turn; the worker runs in the background, wait for its row.
    response = await admin.postForm(`/recipes/${aliceRecipeId}/chat`, {
      question: "How long should the bread toast?",
      back: `/recipes/${aliceRecipeId}`,
    });
    expectStatus(response, 303, "ask chat");
    await waitFor("chat answer", () => {
      const row = queryOne<{ count: number }>(
        db,
        "SELECT COUNT(*) AS count FROM recipe_chat_messages WHERE recipe_id = ? AND role = 'assistant' AND status = 'done'",
        aliceRecipeId,
      );
      return row && row.count > 0 ? row : undefined;
    }, 15_000);

    // Filing / folders and library view.
    response = await admin.postForm(`/recipes/${aliceRecipeId}/filing`, { folder: "breakfast", cuisine: "other" });
    expectStatus(response, 303, "pin filing");
    expectStatus(await admin.postForm("/library/view", { view: "folders" }), 303, "view folders");
    expectStatus(await admin.postForm("/library/view", { view: "az" }), 303, "view az");

    // Settings switches/values.
    expectStatus(await admin.postForm("/settings/measurements", { system: "metric" }), 303, "metric");
    expectStatus(await admin.postForm("/settings/step-moments", { enabled: "on" }), 303, "step moments");
    expectStatus(await admin.postForm("/settings/recipe-chat", { enabled: "on" }), 303, "recipe chat");
    expectStatus(await admin.postForm("/settings/search-engine", { engine: "embeddings" }), 303, "search engine");
    expectStatus(await admin.postForm("/settings/web-search", { provider: "tavily", api_key: "stub-search-key" }), 303, "web search key");

    // --- Group: invite Bob, accept; pending invite for Carol ---
    response = await admin.postForm("/settings/group/invite", { email: "bob@example.test" });
    expectStatus(response, 200, "invite bob");
    const bobInviteToken = await stubMailLink(lab, /\/invites\/([A-Za-z0-9_-]{20,})/);
    if (!bobInviteToken) throw new Error("missing bob invite token");
    response = await bob.postForm(`/invites/${bobInviteToken}/accept`, { email: "" });
    expectStatus(response, 303, "bob accepts invite");

    response = await admin.postForm("/settings/group/invite", { email: "carol@example.test" });
    expectStatus(response, 200, "invite carol");
    const carolInviteToken = await stubMailLink(lab, /\/invites\/([A-Za-z0-9_-]{20,})/);
    if (!carolInviteToken) throw new Error("missing carol invite token");

    // Share Alice's recipe with the group and grant Bob Alice's AI access.
    expectStatus(await admin.postForm(`/recipes/${aliceRecipeId}/share`, { shared: "on" }), 303, "share recipe");
    expectStatus(await admin.postForm("/settings/group/ai-grants", { grantee: bobId }), 303, "grant ai");

    // --- Bob generates a private recipe on Alice's shared AI ---
    response = await bob.postForm("/ai/generate", { prompt: "Bob's private toast" });
    expectStatus(response, 303, "bob generate draft");
    const bobDraft = /^\/ai\/drafts\/([0-9a-f-]+)$/.exec(location(response))?.[1];
    if (!bobDraft) throw new Error(`no bob draft location: ${location(response)}`);
    response = await bob.postForm(`/ai/drafts/${bobDraft}/apply`, { thumbnail: "" });
    expectStatus(response, 303, "bob apply draft");
    const bobRecipeId = /^\/recipes\/([0-9a-f-]+)$/.exec(location(response))?.[1];
    if (!bobRecipeId) throw new Error(`no bob recipe location: ${location(response)}`);

    // --- Devices: pairing code (one live) and two bearer tokens ---
    response = await admin.postForm("/settings/devices/pair", {});
    expectStatus(response, 200, "pair settings");
    const pairCode = /rrhub:1:[^#"\s]+#(\d{4})/.exec(response.body.toString("utf8"))?.[1];
    if (!pairCode) throw new Error("missing pairing code");
    const pairResponse = await new Client(base).req("POST", "/v1/pair", {
      json: { code: pairCode, deviceName: "Alice Phone" },
    });
    expectStatus(pairResponse, 200, "pair device");
    const pairedToken = JSON.parse(pairResponse.body.toString("utf8")).token as string;
    const loginDevice = await new Client(base).req("POST", "/v1/login", {
      json: { username: "alice", password: alicePass, deviceName: "Alice Laptop" },
    });
    expectStatus(loginDevice, 200, "sync login device");
    const loginToken = JSON.parse(loginDevice.body.toString("utf8")).token as string;

    // --- Recovery email: verify Alice's address from the stub mail ---
    response = await admin.postForm("/settings/email", {
      email: "alice@example.test",
      current_password: alicePass,
    });
    expectStatus(response, 303, "set recovery email");
    const verifyToken = await stubMailLink(lab, /\/email\/verify\/([A-Za-z0-9_-]{20,})/);
    if (!verifyToken) throw new Error("missing verification token");
    response = await new Client(base).postForm(`/email/verify/${verifyToken}`, {});
    expectStatus(response, 200, "verify email");

    // Searching refreshes stale recipe vectors inline.
    expectStatus(await admin.get("/?q=toast"), 200, "search alice");
    expectStatus(await bob.get("/?q=toast"), 200, "search bob");
    // Give background embedding/backfill tasks time to finish.
    const recipeIds = [aliceRecipeId, bobRecipeId];
    await waitFor("embeddings", () => {
      const rows = queryAll<{ recipe_id: string }>(db, "SELECT recipe_id FROM recipe_embeddings");
      const ids = new Set(rows.map((r) => r.recipe_id));
      return recipeIds.every((id) => ids.has(id));
    }, 15_000);
    // Let any in-flight nice-to-have background work settle briefly.
    await sleep(200);

    // Capture stable ids from the database.
    const aliceVersions = queryAll<{ id: string; version: number }>(
      db,
      "SELECT id,version FROM recipe_versions WHERE recipe_id = ? ORDER BY version",
      aliceRecipeId,
    );
    const aliceBlocks = queryAll<{ id: string; section: string; position: number }>(
      db,
      "SELECT id,section,position FROM recipe_blocks WHERE recipe_id = ? ORDER BY section,position",
      aliceRecipeId,
    );
    const aliceNotes = queryAll<{ id: string; body: string; has_photo: number }>(
      db,
      "SELECT id,body,(photo_jpeg IS NOT NULL) AS has_photo FROM recipe_notes WHERE recipe_id = ? ORDER BY rowid",
      aliceRecipeId,
    );
    const aliceChat = queryAll<{ id: string; role: string; status: string }>(
      db,
      "SELECT id,role,status FROM recipe_chat_messages WHERE recipe_id = ? ORDER BY rowid",
      aliceRecipeId,
    );
    const groupId = queryOne<{ group_id: string }>(
      db,
      "SELECT group_id FROM group_members WHERE user_id = ?",
      aliceId,
    )?.group_id;
    const endpointRow = queryOne<{ id: string }>(db, "SELECT id FROM ai_endpoints WHERE user_id = ? ORDER BY rowid LIMIT 1", aliceId);
    const deviceRows = queryAll<{ id: string; name: string }>(db, "SELECT id,name FROM sync_devices WHERE user_id = ? ORDER BY created_at", aliceId);
    const pendingInvite = queryOne<{ id: string }>(db, "SELECT id FROM group_invites WHERE inviter_id = ? ORDER BY created_at DESC LIMIT 1", aliceId);
    const blobRows = queryAll<{ blob_id: string }>(db, "SELECT DISTINCT blob_id FROM sync_photo_index WHERE user_id = ? ORDER BY blob_id", aliceId);

    // Capture one mail token for a seeded reset (optional; scenarios can request too).
    // Stop and store the database; checkpoint the WAL into the main file.
    await lab.stopServer("a");
    const sourceDb = path.join(dataDir, "recipes.sqlite3");
    const tmpCopy = path.join(lab.root, "seed-copy.sqlite3");
    cpSync(sourceDb, tmpCopy);
    if (existsSync(`${sourceDb}-wal`)) cpSync(`${sourceDb}-wal`, `${tmpCopy}-wal`);
    if (existsSync(`${sourceDb}-shm`)) cpSync(`${sourceDb}-shm`, `${tmpCopy}-shm`);
    const checkpoint = new DatabaseSync(tmpCopy);
    checkpoint.exec("PRAGMA wal_checkpoint(TRUNCATE)");
    checkpoint.close();
    const finalDb = path.join(lab.root, "seed-final.sqlite3");
    cpSync(tmpCopy, finalDb);

    mkdirSync(path.dirname(SEED_DB), { recursive: true });
    cpSync(finalDb, SEED_DB);
    const cleanPath = SEED_DB;
    // Open once to verify and read a few rows back.
    const check = new DatabaseSync(cleanPath, { readOnly: true });
    const userCount = (check.prepare("SELECT COUNT(*) AS n FROM users").get() as any).n;
    check.close();

    writeFileSync(
      MANIFEST,
      JSON.stringify(
        {
          generatedAt: "2026-12-24T12:00:00.000Z",
          users: {
            alice: { id: aliceId, username: "alice", password: alicePass, email: "alice@example.test" },
            bob: { id: bobId, username: "bob", password: bobPass },
            carol: { id: carolId, username: "carol", password: carolPass },
          },
          recipes: {
            alice: { id: aliceRecipeId, title: "Stub Toast Deluxe", shared: true },
            bob: { id: bobRecipeId, title: "Stub Toast", shared: false },
          },
          versions: { alice: aliceVersions },
          blocks: { alice: aliceBlocks },
          notes: { alice: aliceNotes },
          chats: { alice: aliceChat },
          drafts: { alice: aliceDraftId },
          groups: { alice: groupId },
          endpoints: { alice: endpointRow?.id ?? "" },
          devices: {
            alice: deviceRows,
            phoneToken: pairedToken,
            laptopToken: loginToken,
            pairCode,
          },
          invites: {
            carol: carolInviteToken,
            carolRow: pendingInvite?.id ?? "",
          },
          blobs: { alice: blobRows.map((r) => r.blob_id) },
        },
        null,
        2,
      ),
    );
    console.log(
      `seed database written: ${SEED_DB} (${userCount} accounts, 2 recipes, ${aliceNotes.length} notes, ${aliceChat.length} chat rows)`,
    );
    await cleanup();
  } catch (error) {
    await cleanup();
    throw error;
  }
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
