// First-run setup flow on empty databases: setup page matrix, validation,
// first account creation, initial onboarding pages and sign-in.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A,
  Results, launchBrowser, normalizeHtml, normalizeText, firstDiff, waitLoaded, comparePngBuffers, screenshot,
  settlePage, browserContextOptions, sleep, htmlToText,
} from "./common.mjs";

function matrixVariants() {
  const out = [];
  for (const js of [true, false]) for (const display of ["colour", "eink"]) for (const width of [1280, 820, 390]) out.push({ js, display, width });
  return out;
}

async function captureVariant(browser, side, base, variant, pathname, cookies) {
  const ctx = await browser.newContext(browserContextOptions({ width: variant.width, height: 900, js: variant.js, storageState: cookies ? { cookies, origins: [] } : undefined }));
  await ctx.addCookies([{ name: "recipe_display", value: variant.display, url: base }]);
  const page = await ctx.newPage();
  const logs = { console: [], pageerror: [], bad: [] };
  page.on("console", (m) => { if (m.type() === "error") logs.console.push(m.text()); });
  page.on("pageerror", (e) => logs.pageerror.push(String(e.message || e)));
  page.on("response", (r) => { if (r.status() >= 400) logs.bad.push(`${r.status()} ${new URL(r.url()).pathname}`); });
  const resp = await page.goto(base + pathname, { waitUntil: "load" });
  await waitLoaded(page);
  await settlePage(page, { js: variant.js });
  const html = normalizeHtml(await page.content());
  const png = await screenshot(page);
  const url = normalizeHtml(page.url().replace(base, ""));
  await ctx.close();
  return { html, png, status: resp?.status() || 0, url, logs };
}

async function runMatrix(browser, results, name, pathFor) {
  for (const variant of matrixVariants()) {
    const sideData = {};
    for (const side of ["rust", "blood"]) {
      const spec = pathFor(side);
      sideData[side] = await captureVariant(browser, side, SIDES[side].base, variant, spec.path, spec.cookies);
    }
    const r = sideData.rust, b = sideData.blood;
    const label = `${name}__${variant.width}w-${variant.display}-js-${variant.js ? "on" : "off"}`;
    const keep = variant.width === 1280 && variant.display === "colour" && variant.js;
    const pixel = comparePngBuffers(r.png, b.png, label, { dir: path.join(results.dir, "diffs"), saveEqual: keep });
    const domEqual = r.html === b.html;
    const equal = pixel.equal && domEqual && r.status === b.status && r.url === b.url &&
      JSON.stringify(r.logs) === JSON.stringify(b.logs);
    const parts = [];
    if (!domEqual) { const d = firstDiff(r.html, b.html); parts.push(`DOM differs at ${d.at}: rust="…${d.a}…" blood="…${d.b}…"`); }
    if (!pixel.equal) parts.push(`pixels ${pixel.pixels}/${pixel.total} bbox ${JSON.stringify(pixel.bbox)}`);
    if (r.status !== b.status) parts.push(`status ${r.status} vs ${b.status}`);
    if (r.url !== b.url) parts.push(`url ${r.url} vs ${b.url}`);
    if (JSON.stringify(r.logs) !== JSON.stringify(b.logs)) parts.push(`logs rust=${JSON.stringify(r.logs)} blood=${JSON.stringify(b.logs)}`);
    results.add({
      name: `setup-page:${name}`, variant: `${variant.width}w-${variant.display}-js-${variant.js ? "on" : "off"}`,
      equal, page: name, detail: parts.join(" | "), pixel, files: pixel.files,
    });
  }
}

async function runFlow(side, browser, results) {
  const base = SIDES[side].base;
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: "en-US", timezoneId: "UTC" });
  const page = await ctx.newPage();
  page.setDefaultTimeout(15_000);
  const records = {};
  const logs = { console: [], pageerror: [], failed: [], bad: [] };
  page.on("console", (m) => { if (m.type() === "error") logs.console.push(m.text()); });
  page.on("pageerror", (e) => logs.pageerror.push(String(e.message || e)));
  page.on("requestfailed", (r) => logs.failed.push(`${r.method()} ${r.url()} ${r.failure()?.errorText || ""}`));
  page.on("response", (r) => { if (r.status() >= 400) logs.bad.push(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`); });
  const snap = async (name, extra = {}) => {
    records[name] = {
      url: normalizeHtml(page.url().replace(base, "")),
      title: await page.title(),
      html: normalizeHtml(await page.content()),
      text: normalizeText(await page.locator("body").innerText().catch(() => "")),
      extra,
    };
  };
  // First visit redirects to setup
  let resp = await page.goto(base + "/", { waitUntil: "load" });
  await waitLoaded(page);
  await snap("01-first-visit", { status: resp?.status() });
  // invalid: passwords differ
  await page.fill("#username", "alice");
  await page.fill("#password", "alice-pass-1234");
  await page.fill("#confirm_password", "different-1234");
  await page.click('button[type="submit"]');
  await waitLoaded(page);
  await page.waitForTimeout(250);
  await snap("02-setup-mismatch", { focus: await page.evaluate(() => document.activeElement?.id || "") });
  // too short
  await page.fill("#username", "alice");
  await page.fill("#password", "short");
  await page.fill("#confirm_password", "short");
  await page.click('button[type="submit"]');
  await waitLoaded(page);
  await page.waitForTimeout(250);
  await snap("03-setup-short");
  // valid
  await page.fill("#username", "alice");
  await page.fill("#password", A.password);
  await page.fill("#confirm_password", A.password);
  const nav = page.waitForEvent("framenavigated", { timeout: 10_000 }).catch(() => null);
  await page.click('button[type="submit"]');
  await nav;
  await waitLoaded(page);
  await page.waitForTimeout(300);
  await snap("04-after-setup-onboarding");
  // onboarding api-key page
  await page.goto(base + "/onboarding/api-key", { waitUntil: "load" });
  await waitLoaded(page);
  await snap("05-onboarding-api-key");
  // back and skip
  await page.goto(base + "/onboarding", { waitUntil: "load" });
  await waitLoaded(page);
  const skipWait = page.waitForResponse((r) => r.request().method() === "GET" && new URL(r.url()).pathname === "/" && r.status() === 200, { timeout: 8000 }).catch(() => null);
  await page.click('form[action="/onboarding/skip"] button');
  await skipWait;
  await page.waitForTimeout(350);
  await snap("06-home-after-skip");
  // sign out via account menu
  await page.click("[data-account-menu] summary");
  const navOut = page.waitForEvent("framenavigated", { timeout: 10_000 }).catch(() => null);
  await page.click('form[action="/logout"] button');
  await navOut;
  await waitLoaded(page);
  await snap("07-login-after-logout");
  // wrong password then right
  await page.fill("#username", "alice");
  await page.fill("#password", "wrong-password");
  await page.click('button[type="submit"]');
  await waitLoaded(page);
  await snap("08-login-wrong");
  await page.fill("#username", "alice");
  await page.fill("#password", A.password);
  await page.click('button[type="submit"]');
  await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
  await waitLoaded(page);
  await snap("09-login-right");
  // /setup now redirects to login
  resp = await page.goto(base + "/setup", { waitUntil: "load" });
  await waitLoaded(page);
  await snap("10-setup-now-redirect", { status: resp?.status() });
  const cookies = await ctx.cookies();
  await ctx.close();
  return { records, logs, cookies };
}

function compareRecords(results, key, r, b) {
  if (!r || !b) { results.add({ name: `setup:${key}`, equal: false, detail: `only ${r ? "rust" : "blood"}` }); return; }
  const diffs = [];
  for (const f of ["url", "title", "html", "text"]) {
    if ((r[f] ?? "") !== (b[f] ?? "")) {
      const d = firstDiff(r[f] ?? "", b[f] ?? "");
      diffs.push(`${f} differs at ${d?.at}: rust="…${d?.a}…" blood="…${d?.b}…"`);
    }
  }
  if (JSON.stringify(r.extra ?? {}) !== JSON.stringify(b.extra ?? {})) diffs.push(`extra rust=${JSON.stringify(r.extra)} blood=${JSON.stringify(b.extra)}`);
  results.add({ name: `setup:${key}`, equal: diffs.length === 0, detail: diffs.join(" | ") });
}

async function main() {
  const results = new Results("setup");
  const browser = await launchBrowser("chromium");
  // Setup page matrix before any account exists.
  await runMatrix(browser, results, "setup", () => ({ path: "/setup", cookies: null }));
  const rust = await runFlow("rust", browser, results);
  const blood = await runFlow("blood", browser, results);
  for (const key of [...new Set([...Object.keys(rust.records), ...Object.keys(blood.records)])].sort()) {
    compareRecords(results, key, rust.records[key], blood.records[key]);
  }
  results.add({ name: "setup:logs", equal: JSON.stringify(rust.logs) === JSON.stringify(blood.logs), detail: `rust=${JSON.stringify(rust.logs)} blood=${JSON.stringify(blood.logs)}` });
  // Initial onboarding pages matrix with the new account's cookies.
  await runMatrix(browser, results, "onboarding-new", (side) => ({ path: "/onboarding", cookies: side === "rust" ? rust.cookies : blood.cookies }));
  await runMatrix(browser, results, "onboarding-api-key-new", (side) => ({ path: "/onboarding/api-key", cookies: side === "rust" ? rust.cookies : blood.cookies }));
  await browser.close();
  results.finish({});
}

main().catch((e) => { console.error(e); process.exit(1); });
