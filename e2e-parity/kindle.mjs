// Old Kindle: the ES5 app.js with fetch, EventSource, Promise and
// Element.prototype.closest removed before any script runs, on a Kindle user
// agent (automatic display mode -> e-ink). Checks that pages render, app.js
// and htmx work, and Rust main and Blood blood-join behave the same.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A, ALICE_RECIPE, BLOCK_ING_0, REEL,
  Results, launchBrowser, normalizeHtml, normalizeText, firstDiff, waitLoaded, sleep, comparePngBuffers, screenshot,
} from "./common.mjs";

async function waitForState(page, predicate, timeout = 10_000, interval = 150) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    try { if (await page.evaluate(predicate)) return true; } catch (e) {}
    await sleep(interval);
  }
  return false;
}

const KINDLE_UA = "Mozilla/5.0 (X11; U; Linux armv7l like Android; en-us) AppleWebKit/531.2+ (KHTML, like Gecko) Version/5.0 Safari/533.2+ Kindle/3.0+";

async function makeContext(browser) {
  const ctx = await browser.newContext({
    viewport: { width: 1280, height: 900 },
    userAgent: KINDLE_UA,
    locale: "en-US",
    timezoneId: "UTC",
    reducedMotion: "reduce",
  });
  await ctx.addInitScript(() => {
    for (const name of ["fetch", "EventSource", "Promise"]) {
      try { Object.defineProperty(window, name, { value: undefined, configurable: true, writable: true }); } catch (e) { try { delete window[name]; } catch (e2) {} }
    }
    try {
      Object.defineProperty(Element.prototype, "closest", { value: undefined, configurable: true, writable: true });
    } catch (e) { try { delete Element.prototype.closest; } catch (e2) {} }
  });
  return ctx;
}

async function runSide(side, browser, results) {
  const ctx = await makeContext(browser);
  const base = SIDES[side].base;
  const records = {};
  const logs = { console: [], pageerror: [], failed: [], bad: [] };
  const hook = (p) => {
    p.on("console", (m) => { if (m.type() === "error") logs.console.push(m.text()); });
    p.on("pageerror", (e) => logs.pageerror.push(String(e.message || e)));
    p.on("requestfailed", (r) => logs.failed.push(`${r.method()} ${r.url()} ${r.failure()?.errorText || ""}`));
    p.on("response", (r) => { if (r.status() >= 400) logs.bad.push(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`); });
  };
  ctx.on("page", hook);
  const page = await ctx.newPage();
  hook(page);
  page.setDefaultTimeout(15_000);
  const go = async (p) => { await page.goto(base + p, { waitUntil: "load" }); await waitLoaded(page); };
  const snap = async (name, extra = {}) => {
    records[name] = {
      url: normalizeHtml(page.url().replace(base, "")),
      title: await page.title(),
      html: normalizeHtml(await page.content()),
      text: normalizeText(await page.locator("body").innerText().catch(() => "")),
      extra,
    };
  };
  const shots = {};
  const shot = async (name) => {
    try { shots[name] = await screenshot(page); } catch (e) { shots[name] = Buffer.alloc(0); }
  };

  try {
    await go("/login");
    const apis = await page.evaluate(() => ({
      fetch: typeof window.fetch,
      eventSource: typeof window.EventSource,
      promise: typeof window.Promise,
      closest: typeof Element.prototype.closest,
    }));
    records["00-modern-apis"] = { extra: apis };
    await page.fill("#username", A.username);
    await page.fill("#password", A.password);
    await page.click('button[type="submit"]');
    await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(page);
    await snap("01-home", { kindleCss: await page.evaluate(() => getComputedStyle(document.body).backgroundColor) });
    await shot("home-1280");

    // live search uses XHR without Promise/fetch
    await page.locator("#search-q").type("toast", { delay: 50 });
    await waitForState(page, () => (document.querySelector("#search-title h1")?.textContent || "").includes("Results for"), 8000);
    await page.waitForTimeout(200);
    await snap("02-search", { url: page.url().replace(base, "") });
    await page.locator("#search-q").fill("");
    await waitForState(page, () => (document.querySelector("#search-title h1")?.textContent || "").trim() === "Recipes", 8000);
    await snap("03-search-cleared");

    // recipe edit open/cancel and photo prompt (app.js delegated listeners)
    await go(`/recipes/${ALICE_RECIPE}`);
    await snap("04-recipe");
    await shot("recipe-1280");
    await page.click(`[data-edit-block="${BLOCK_ING_0}"]`);
    await page.waitForSelector(`#edit-${BLOCK_ING_0}:not([hidden])`);
    records["05-edit-open"] = { extra: { focused: await page.evaluate(() => document.activeElement?.getAttribute("name") || document.activeElement?.tagName || "") } };
    await page.click(`#edit-${BLOCK_ING_0} a[data-edit-cancel]`);
    await page.waitForTimeout(120);
    records["06-edit-cancel"] = { extra: { active: await page.evaluate(() => ({ attr: document.activeElement?.getAttribute("data-edit-block") || "", cls: document.activeElement?.className || "" })) } };
    const plate = page.locator("[data-photo-trigger]");
    if (await plate.count()) {
      await plate.click();
      await page.waitForTimeout(120);
      records["07-photo-prompt"] = { extra: { hidden: await page.locator("[data-photo-prompt]").evaluate((el) => el.hidden) } };
      await page.keyboard.press("Escape");
      await page.waitForTimeout(100);
      records["08-photo-prompt-closed"] = { extra: { hidden: await page.locator("[data-photo-prompt]").evaluate((el) => el.hidden) } };
    }

    // chat works (XHR, no fetch/EventSource/Promise)
    const disc = page.locator(".chat-disclosure");
    if ((await disc.getAttribute("open")) === null) { await page.locator("[data-chat-toggle]").click(); await page.waitForTimeout(150); }
    await page.fill("[data-chat-question]", "How long should I toast it?");
    await page.locator('form[action$="/chat"] button.primary').click();
    await waitForState(page, () => !!document.querySelector(".chat-answer .chat-bubble:not(.is-pending):not(.is-failed)"), 12_000);
    await page.waitForTimeout(300);
    await snap("09-chat-answered");

    // settings form save via htmx XHR
    await go("/settings");
    await snap("10-settings");
    await page.locator('form[action="/settings/measurements"] input[value="imperial"]').check();
    const waitSet = page.waitForResponse((r) => r.request().method() === "GET" && r.url().endsWith("/settings") && r.status() === 200, { timeout: 8000 }).catch(() => null);
    await page.locator('form[action="/settings/measurements"] button.primary').click();
    await waitSet;
    await page.waitForTimeout(300);
    await snap("11-settings-units-saved");
    // back to metric so repeated runs keep state close
    await page.locator('form[action="/settings/measurements"] input[value="metric"]').check();
    const waitSet2 = page.waitForResponse((r) => r.request().method() === "GET" && r.url().endsWith("/settings") && r.status() === 200, { timeout: 8000 }).catch(() => null);
    await page.locator('form[action="/settings/measurements"] button.primary').click();
    await waitSet2;
    await page.waitForTimeout(200);

    // add recipe card link slips (links parsed by app.js)
    await go("/recipes/new");
    const links = [
      REEL,
      "https://www.facebook.com/watch?v=123456",
      "https://www.instagram.com/reel/foo%2Fbar/",
      "https://user@www.instagram.com/reel/abc/",
      "HTTPS://WWW.INSTAGRAM.COM/REEL/UP/",
      "https://example.com/toast",
    ];
    const slips = {};
    for (const link of links) {
      await page.fill("#recipe-prompt", link);
      await page.waitForTimeout(120);
      slips[link] = normalizeText(await page.locator("[data-link-slips]").innerText().catch(() => ""));
    }
    records["12-add-recipe-link-slips"] = { extra: slips };
    await page.fill("#recipe-prompt", `A dish ${REEL}`);
    await page.waitForTimeout(150);
    await snap("13-add-recipe-video-link");
    await shot("add-recipe-1280");

    // display settings under Kindle UA: automatic mode says this browser is a Kindle
    await go("/settings/display");
    await snap("14-display-page", { bodyBg: await page.evaluate(() => getComputedStyle(document.body).backgroundColor) });

    // mobile width in e-ink
    await page.setViewportSize({ width: 390, height: 844 });
    await go("/");
    await shot("home-390");
    await snap("15-home-mobile");
    await go(`/recipes/${ALICE_RECIPE}`);
    await shot("recipe-390");
    await snap("16-recipe-mobile");
    await page.setViewportSize({ width: 1280, height: 900 });
  } catch (e) {
    records["ERROR"] = { error: String(e.stack || e).slice(0, 1200) };
    console.log(`[kindle ${side}] ERROR: ${e.message}`);
  }
  await ctx.close();
  return { records, logs, shots };
}

function compareAll(results, rust, blood) {
  const keys = new Set([...Object.keys(rust.records), ...Object.keys(blood.records)]);
  for (const key of [...keys].sort()) {
    const r = rust.records[key], b = blood.records[key];
    if (!r || !b) { results.add({ name: `kindle:${key}`, equal: false, detail: `only ${r ? "rust" : "blood"}` }); continue; }
    if (r.error || b.error) { results.add({ name: `kindle:${key}`, equal: false, detail: `rust=${r.error || "ok"} blood=${b.error || "ok"}` }); continue; }
    const diffs = [];
    for (const f of ["url", "title", "html", "text"]) {
      if ((r[f] ?? "") !== (b[f] ?? "")) {
        const d = firstDiff(r[f] ?? "", b[f] ?? "");
        diffs.push(`${f} differs at ${d?.at}: rust="…${d?.a}…" blood="…${d?.b}…"`);
      }
    }
    if (JSON.stringify(r.extra ?? {}) !== JSON.stringify(b.extra ?? {})) diffs.push(`extra rust=${JSON.stringify(r.extra)} blood=${JSON.stringify(b.extra)}`);
    if (diffs.length) {
      const dir = path.join(results.dir, "diffs");
      fs.mkdirSync(dir, { recursive: true });
      if (r.html) fs.writeFileSync(path.join(dir, `${key}__rust.html`), r.html);
      if (b.html) fs.writeFileSync(path.join(dir, `${key}__blood.html`), b.html);
    }
    results.add({ name: `kindle:${key}`, equal: diffs.length === 0, detail: diffs.join(" | ") });
  }
  for (const name of new Set([...Object.keys(rust.shots), ...Object.keys(blood.shots)])) {
    const r = rust.shots[name], b = blood.shots[name];
    if (!r || !b) { results.add({ name: `kindle-shot:${name}`, equal: false, detail: `one side missing` }); continue; }
    const cmp = comparePngBuffers(r, b, `kindle-${name}`, { dir: path.join(results.dir, "diffs") });
    results.add({ name: `kindle-shot:${name}`, equal: cmp.equal, detail: cmp.equal ? undefined : `pixels ${cmp.pixels}/${cmp.total} bbox ${JSON.stringify(cmp.bbox)}`, files: cmp.files });
  }
  const cleanLogs = (l) => ({ console: l.console, pageerror: l.pageerror, bad: l.bad, failed: l.failed.filter((x) => !/ERR_ABORTED|NS_BINDING_ABORTED/.test(x)) });
  results.add({ name: "kindle:logs", equal: JSON.stringify(cleanLogs(rust.logs)) === JSON.stringify(cleanLogs(blood.logs)), detail: `rust=${JSON.stringify(cleanLogs(rust.logs))} blood=${JSON.stringify(cleanLogs(blood.logs))}` });
}

async function main() {
  const results = new Results("kindle");
  const browser = await launchBrowser("chromium");
  const rust = await runSide("rust", browser, results);
  const blood = await runSide("blood", browser, results);
  fs.writeFileSync(path.join(results.dir, "rust-records.json"), JSON.stringify({ records: rust.records, logs: rust.logs }, null, 2));
  fs.writeFileSync(path.join(results.dir, "blood-records.json"), JSON.stringify({ records: blood.records, logs: blood.logs }, null, 2));
  compareAll(results, rust, blood);
  await browser.close();
  results.finish({});
}

main().catch((e) => { console.error(e); process.exit(1); });
