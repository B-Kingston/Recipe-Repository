// Shared helpers for the Rust-vs-Blood browser parity suite.
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { chromium, firefox, webkit, request } from "playwright";
import pixelmatch from "pixelmatch";
import { PNG } from "pngjs";
import AxeBuilder from "@axe-core/playwright";

export const REPO = path.resolve(import.meta.dirname, "..");
export const OUT = process.env.OUT_DIR || path.join(REPO, "e2e-parity", "results");
export const SIDES = {
  rust: { base: "http://127.0.0.1:3301", stub: "http://127.0.0.1:3311", image: "wb-rust:main" },
  blood: { base: "http://127.0.0.1:3302", stub: "http://127.0.0.1:3312", image: "wb-blood:join" },
};
export const SAMPLE_JPG = path.join(REPO, "blood/parity/sample.jpg");
export const MANIFEST = JSON.parse(fs.readFileSync(path.join(REPO, "blood/parity/fixtures/manifest.json"), "utf8"));
export const A = MANIFEST.users.alice;
export const B = MANIFEST.users.bob;
export const C = MANIFEST.users.carol;
export const ALICE_RECIPE = MANIFEST.recipes.alice.id;
export const BOB_RECIPE = MANIFEST.recipes.bob.id;
export const ALICE_DRAFT = MANIFEST.drafts.alice;
export const ALICE_ENDPOINT = MANIFEST.endpoints.alice;
export const VERSION_1 = MANIFEST.versions.alice.find((v) => v.version === 1).id;
export const VERSION_2 = MANIFEST.versions.alice.find((v) => v.version === 2).id;
export const BLOCK_ING_0 = MANIFEST.blocks.alice.find((b) => b.section === "ingredient" && b.position === 0).id;
export const BLOCK_ING_1 = MANIFEST.blocks.alice.find((b) => b.section === "ingredient" && b.position === 1).id;
export const BLOCK_STEP_0 = MANIFEST.blocks.alice.find((b) => b.section === "step" && b.position === 0).id;
export const BLOCK_STEP_1 = MANIFEST.blocks.alice.find((b) => b.section === "step" && b.position === 1).id;
export const NOTE_PHOTO = MANIFEST.notes.alice.find((n) => n.has_photo === 1).id;
export const NOTE_TEXT = MANIFEST.notes.alice.find((n) => n.has_photo === 0).id;
export const CHAT_USER = MANIFEST.chats.alice.find((c) => c.role === "user").id;
export const CHAT_ASSISTANT = MANIFEST.chats.alice.find((c) => c.role === "assistant").id;
export const INVITE_CAROL = MANIFEST.invites.carol;
export const DEVICE_PHONE = MANIFEST.devices.alice.find((d) => d.name === "Alice Phone").id;
export const PHONE_TOKEN = MANIFEST.devices.phoneToken;
export const REEL = "https://www.instagram.com/reel/STUB123/";
export const BROKEN_REEL = "https://www.instagram.com/reel/broken/";
export const UUID_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/g;

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

export function sha(buf) {
  return crypto.createHash("sha256").update(buf).digest("hex");
}

export function sanitize(name) {
  return String(name).replace(/[^A-Za-z0-9_.-]+/g, "_").replace(/^_+|_+$/g, "");
}

export function normalizeHtml(text) {
  return String(text)
    .replace(UUID_RE, "<uuid>")
    .replace(/(Run )[0-9a-f]{8}\b/g, "$1<run>")
    .replace(/127\.0\.0\.1:330[12]/g, "127.0.0.1:<port>")
    .replace(/\/invites\/[A-Za-z0-9_-]{20,}/g, "/invites/<token>")
    .replace(/<svg class="pairing-qr"[\s\S]*?<\/svg>/g, '<svg class="pairing-qr">…</svg>')
    .replace(/(<p class="pairing-code"><code>)\d{4}(<\/code>)/g, "$1<code>$2")
    .replace(/(recipe_session=)[^;"]+/g, "$1<session>")
    .replace(/\b\d+ min ago\b/g, "<age> min ago");
}

export function normalizeText(text) {
  return normalizeHtml(text).replace(/\s+/g, " ").trim();
}

export function firstDiff(a, b, context = 180) {
  a = String(a);
  b = String(b);
  let i = 0;
  const n = Math.min(a.length, b.length);
  while (i < n && a.charCodeAt(i) === b.charCodeAt(i)) i += 1;
  if (i === n && a.length === b.length) return null;
  const start = Math.max(0, i - context);
  return {
    at: i,
    a: a.slice(start, Math.min(a.length, i + context)),
    b: b.slice(start, Math.min(b.length, i + context)),
    aLength: a.length,
    bLength: b.length,
  };
}

/** Text-only view of an HTML document (roughly what a person reads). */
export function htmlToText(html) {
  return String(html)
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<svg[\s\S]*?<\/svg>/gi, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&#10003;/g, "✓")
    .replace(/&mdash;/g, "—")
    .replace(/&hellip;/g, "…")
    .replace(/&middot;/g, "·")
    .replace(/&ldquo;/g, "“")
    .replace(/&rdquo;/g, "”")
    .replace(/&rsquo;/g, "’")
    .replace(/\s+/g, " ")
    .trim();
}

export class Results {
  constructor(suite) {
    this.suite = suite;
    this.dir = path.join(OUT, suite);
    fs.mkdirSync(this.dir, { recursive: true });
    this.entries = [];
    this.started = new Date().toISOString();
  }
  add(entry) {
    const row = { suite: this.suite, ...entry };
    this.entries.push(row);
    if (process.env.VERBOSE === "1" || row.equal === false) {
      console.log(`[${this.suite}] ${row.equal === false ? "DIFF" : "ok"} ${row.name}${row.variant ? " " + row.variant : ""}${row.detail ? " — " + String(row.detail).slice(0, 240) : ""}`);
    }
  }
  finish(extra = {}) {
    const failed = this.entries.filter((e) => e.equal === false).length;
    const summary = { suite: this.suite, started: this.started, finished: new Date().toISOString(), total: this.entries.length, failed, ...extra, entries: this.entries };
    fs.writeFileSync(path.join(this.dir, "results.json"), JSON.stringify(summary, null, 2));
    console.log(`[${this.suite}] ${this.entries.length} checks, ${failed} differences -> ${path.join(this.dir, "results.json")}`);
    return summary;
  }
}

/** Launch one of the Playwright browser engines inside the browser container. */
export async function launchBrowser(engine = "chromium") {
  const type = engine === "firefox" ? firefox : engine === "webkit" ? webkit : chromium;
  const args = engine === "chromium" ? ["--disable-dev-shm-usage", "--font-render-hinting=none", "--disable-lcd-text"] : [];
  return type.launch({ headless: true, args });
}

/** Log in through the HTTP API and return the cookie storage state. */
export async function apiLogin(side, username, password) {
  const { base } = SIDES[side];
  const ctx = await request.newContext({ baseURL: base, ignoreHTTPSErrors: true });
  const res = await ctx.post("/login", {
    form: { username, password, next: "/" },
    maxRedirects: 0,
    headers: { origin: base, "sec-fetch-site": "same-origin" },
  });
  if (res.status() !== 303) throw new Error(`login ${side}/${username} -> ${res.status()} ${(await res.text()).slice(0, 200)}`);
  const state = await ctx.storageState();
  await ctx.dispose();
  if (!state.cookies.some((c) => c.name === "recipe_session")) throw new Error(`login ${side}/${username}: no recipe_session cookie`);
  return state;
}

/** A request context logged in as `username`. */
export async function apiContext(side, username, password) {
  const { base } = SIDES[side];
  const state = await apiLogin(side, username, password);
  return request.newContext({ baseURL: base, ignoreHTTPSErrors: true, storageState: state });
}

export async function postForm(ctx, pathname, form, opts = {}) {
  const { base } = SIDES.rust;
  return ctx.post(pathname, {
    form,
    maxRedirects: opts.maxRedirects ?? 0,
    headers: { origin: opts.origin || (ctx._options?.baseURL || base), "sec-fetch-site": "same-origin", ...(opts.headers || {}) },
  });
}

export function cookieHeader(storageState) {
  return storageState.cookies.map((c) => `${c.name}=${c.value}`).join("; ");
}

/** Stub control: /__set, /__hold, /__release, /__reset, /__log, /__state. */
export async function stubControl(side, action, body = {}) {
  const url = `${SIDES[side].stub}/__${action}`;
  const res = await fetch(url, {
    method: action === "log" || action === "state" ? "GET" : "POST",
    headers: { "content-type": "application/json" },
    body: action === "log" || action === "state" ? undefined : JSON.stringify(body),
  });
  if (!res.ok) throw new Error(`stub ${side} ${action} -> ${res.status} ${await res.text()}`);
  return res.json();
}

export async function waitFor(fn, label, timeoutMs = 20_000, intervalMs = 100) {
  const deadline = Date.now() + timeoutMs;
  let last;
  while (Date.now() < deadline) {
    try {
      const value = await fn();
      if (value) return value;
    } catch (e) {
      last = e;
    }
    await sleep(intervalMs);
  }
  throw new Error(`timed out waiting for ${label}${last ? `: ${last.message || last}` : ""}`);
}

/** Create the extra page states the screenshot/axe crawl needs on one side. */
export async function prepareSideState(side) {
  const alice = await apiContext(side, A.username, A.password);
  const bob = await apiContext(side, B.username, B.password);
  const base = SIDES[side].base;
  const headers = { origin: base, "sec-fetch-site": "same-origin" };

  async function startImport(prompt) {
    const res = await alice.post("/ai/generate", {
      form: { prompt, video_options: "1", use_description: "on", use_audio: "on", use_ocr: "on" },
      maxRedirects: 0,
      headers,
    });
    const loc = res.headers()["location"] || "";
    const m = /^\/ai\/import\/([0-9a-f-]+)$/.exec(loc);
    if (!m) throw new Error(`import start ${side}: status ${res.status()} location ${loc}`);
    const run = m[1];
    await waitFor(async () => {
      const r = await alice.get(`/ai/import/${run}/events?since=0`, { headers });
      const t = await r.text();
      return t.includes('"done":true') ? t : undefined;
    }, `import ${side} ${run} done`, 30_000, 150);
    const page = await alice.get(`/ai/import/${run}`);
    const html = await page.text();
    const draft = /\/ai\/drafts\/([0-9a-f-]{36})/.exec(html)?.[1] || "";
    return { run, draft };
  }

  const okImport = await startImport(`Use salted butter ${REEL}`);
  const failedImport = await startImport(BROKEN_REEL);

  const debugRes = await alice.post("/settings/media-debug", {
    form: { urls: REEL },
    maxRedirects: 0,
    headers,
  });
  const debugLoc = debugRes.headers()["location"] || "";
  const debugRun = /^\/settings\/media-debug\/([0-9a-f-]+)/.exec(debugLoc)?.[1] || "";
  if (!debugRun) throw new Error(`media debug start ${side}: ${debugRes.status()} ${debugLoc}`);
  await waitFor(async () => {
    const r = await alice.get(`/settings/media-debug/${debugRun}`);
    return (await r.text()).includes("All URLs finished.");
  }, `media debug ${side} finished`, 30_000, 200);

  const state = {
    aliceState: await alice.storageState(),
    bobState: await bob.storageState(),
    importRun: okImport.run,
    importDraft: okImport.draft,
    failedRun: failedImport.run,
    failedDraft: failedImport.draft,
    debugRun,
  };
  await alice.dispose();
  await bob.dispose();
  return state;
}

/** Scroll through a page so lazy images load, then return to the top. */
export async function settlePage(page, opts = {}) {
  if (opts.js === false) {
    // With page scripting disabled an evaluate returning a Promise can hang waiting on microtasks.
    await page.waitForTimeout(80);
    return;
  }
  try {
    await page.evaluate(async () => {
      if (document.fonts && document.fonts.ready) { try { await document.fonts.ready; } catch (e) {} }
      const root = document.documentElement;
      const oldBehavior = root ? root.style.scrollBehavior : "";
      if (root) root.style.scrollBehavior = "auto";
      // Force lazy images to load and wait for them, so full-page screenshots
      // from two sequential captures have the same height and pixels.
      for (const img of document.images) img.loading = "eager";
      const height = document.documentElement.scrollHeight;
      const step = Math.max(300, Math.floor(window.innerHeight * 0.8));
      for (let y = 0; y <= height; y += step) {
        window.scrollTo(0, y);
        await new Promise((r) => setTimeout(r, 5));
      }
      for (let i = 0; i < 80; i += 1) {
        const pending = Array.from(document.images).filter((img) => !img.complete);
        if (!pending.length) break;
        await new Promise((r) => setTimeout(r, 50));
      }
      window.scrollTo(0, 0);
      await new Promise((r) => requestAnimationFrame(() => r()));
      if (root) root.style.scrollBehavior = oldBehavior;
    });
  } catch (e) {
    await page.waitForTimeout(80);
  }
}

export function decodePng(buf) {
  return PNG.sync.read(buf);
}

/** Fill rectangles (viewport/page coordinates at scroll 0) in a PNG buffer
 * with the local background colour (used to mask random run ids when page
 * JavaScript is disabled, where addStyleTag cannot run). */
export function maskPngRects(buf, rects) {
  if (!buf.length || !rects.length) return buf;
  const png = decodePng(buf);
  for (const r of rects) {
    const x0 = Math.max(0, Math.floor(r.x));
    const y0 = Math.max(0, Math.floor(r.y));
    const x1 = Math.min(png.width, Math.ceil(r.x + r.width));
    const y1 = Math.min(png.height, Math.ceil(r.y + r.height));
    if (x1 <= x0 || y1 <= y0) continue;
    const sx = Math.max(0, x0 - 3);
    const sy = Math.max(0, y0 - 3);
    const base = (sy * png.width + sx) * 4;
    const fill = [png.data[base], png.data[base + 1], png.data[base + 2], png.data[base + 3]];
    for (let y = y0; y < y1; y += 1) {
      for (let x = x0; x < x1; x += 1) {
        const i = (y * png.width + x) * 4;
        png.data[i] = fill[0]; png.data[i + 1] = fill[1]; png.data[i + 2] = fill[2]; png.data[i + 3] = fill[3];
      }
    }
  }
  return PNG.sync.write(png);
}

/** Compare two PNG buffers; returns stats and, if wanted, writes diff artifacts. */
export function comparePngBuffers(aBuf, bBuf, label, opts = {}) {
  const savePair = (diffPng) => {
    if (!opts.dir) return undefined;
    fs.mkdirSync(opts.dir, { recursive: true });
    const base = sanitize(label);
    fs.writeFileSync(path.join(opts.dir, `${base}__rust.png`), aBuf);
    fs.writeFileSync(path.join(opts.dir, `${base}__blood.png`), bBuf);
    if (diffPng) fs.writeFileSync(path.join(opts.dir, `${base}__diff.png`), diffPng);
    return {
      rust: path.relative(OUT, path.join(opts.dir, `${base}__rust.png`)),
      blood: path.relative(OUT, path.join(opts.dir, `${base}__blood.png`)),
      diff: diffPng ? path.relative(OUT, path.join(opts.dir, `${base}__diff.png`)) : undefined,
    };
  };
  if (sha(aBuf) === sha(bBuf)) {
    const files = opts.saveEqual ? savePair(null) : undefined;
    return { equal: true, exactBytes: true, width: 0, height: 0, pixels: 0, total: 0, ratio: 0, bbox: null, files };
  }
  const a = decodePng(aBuf);
  const b = decodePng(bBuf);
  if (a.width !== b.width || a.height !== b.height) {
    const files = opts.dir ? savePair(null) : undefined;
    return {
      equal: false,
      exactBytes: false,
      width: a.width, height: a.height, widthB: b.width, heightB: b.height,
      pixels: Math.max(a.width * a.height, b.width * b.height),
      total: Math.max(a.width * a.height, b.width * b.height),
      ratio: 1, bbox: [0, 0, Math.max(a.width, b.width), Math.max(a.height, b.height)], sizeDiff: true, files,
    };
  }
  const diff = new PNG({ width: a.width, height: a.height });
  const threshold = opts.threshold ?? 0.1;
  const pixels = pixelmatch(a.data, b.data, diff.data, a.width, a.height, { threshold, includeAA: false, alpha: 0.1, diffMask: false });
  let minX = a.width, minY = a.height, maxX = -1, maxY = -1;
  if (pixels > 0) {
    const da = a.data, db = b.data;
    for (let y = 0; y < a.height; y++) {
      for (let x = 0; x < a.width; x++) {
        const i = (y * a.width + x) * 4;
        if (da[i] !== db[i] || da[i + 1] !== db[i + 1] || da[i + 2] !== db[i + 2] || da[i + 3] !== db[i + 3]) {
          if (x < minX) minX = x;
          if (x > maxX) maxX = x;
          if (y < minY) minY = y;
          if (y > maxY) maxY = y;
        }
      }
    }
  }
  const result = {
    equal: pixels === 0,
    exactBytes: false,
    width: a.width, height: a.height,
    pixels, total: a.width * a.height, ratio: +(pixels / (a.width * a.height)).toFixed(6),
    bbox: pixels ? [minX, minY, maxX, maxY] : null,
  };
  if ((!result.equal || opts.saveEqual) && opts.dir) {
    result.files = savePair(result.equal ? null : PNG.sync.write(diff));
  }
  return result;
}

export async function screenshot(page) {
  return page.screenshot({ fullPage: true, animations: "disabled", caret: "hide", scale: "css" });
}

/** Run axe on the current page and normalise findings. */
export async function runAxe(page) {
  const results = await new AxeBuilder({ page }).analyze();
  return results.violations.map((v) => ({
    id: v.id,
    impact: v.impact || "none",
    help: v.help,
    nodes: v.nodes.map((n) => ({
      target: normalizeHtml(n.target.join(" ")),
      html: normalizeHtml(n.html).slice(0, 500),
      failureSummary: n.failureSummary || "",
    })),
  }));
}

export function axeKey(v) {
  return `${v.id}::${v.nodes.map((n) => normalizeHtml(n.target)).sort().join("|")}`;
}

export function axeSummary(violations) {
  return violations.map((v) => ({
    id: v.id, impact: v.impact, help: v.help,
    count: v.nodes.length,
    targets: v.nodes.map((n) => n.target).slice(0, 8),
  }));
}

/** Wait for the htmx/vanilla scripts to finish after a load. */
export async function waitLoaded(page) {
  await page.waitForLoadState("load").catch(() => {});
  await sleep(80);
}

export function browserContextOptions(cfg = {}) {
  return {
    viewport: { width: cfg.width ?? 1280, height: cfg.height ?? 900 },
    javaScriptEnabled: cfg.js !== false,
    colorScheme: cfg.colorScheme || "light",
    reducedMotion: "reduce",
    locale: "en-US",
    timezoneId: "UTC",
    deviceScaleFactor: 1,
    userAgent: cfg.userAgent,
    storageState: cfg.storageState,
  };
}
