// htmx parity: boosted navigation, history, reload, addresses after posts,
// flash notices once, error pages, focus and scroll after swaps, double
// clicks, slow network, and a connection lost during a video import.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A, ALICE_RECIPE, BLOCK_ING_0, REEL,
  Results, launchBrowser, normalizeHtml, normalizeText, firstDiff, waitLoaded, stubControl, sleep, sanitize,
} from "./common.mjs";

const blk = BLOCK_ING_0;

class Run {
  constructor(side, ctx, results) {
    this.side = side;
    this.base = SIDES[side].base;
    this.ctx = ctx;
    this.results = results;
    this.records = {};
    this.logs = { console: [], pageerror: [], failed: [], bad: [] };
    this.dialogs = [];
    ctx.on("page", (p) => this.hook(p));
  }
  hook(page) {
    page.on("console", (m) => { if (m.type() === "error") this.logs.console.push(m.text()); });
    page.on("pageerror", (e) => this.logs.pageerror.push(String(e.message || e)));
    page.on("requestfailed", (r) => this.logs.failed.push(`${r.method()} ${r.url()} ${r.failure()?.errorText || ""}`));
    page.on("response", (r) => { if (r.status() >= 400) this.logs.bad.push(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`); });
    page.on("dialog", async (d) => { this.dialogs.push(d.message()); try { await d.accept(); } catch (e) {} });
  }
  async page() { const p = await this.ctx.newPage(); this.hook(p); p.setDefaultTimeout(15_000); return p; }
  async goto(page, p) { await page.goto(this.base + p, { waitUntil: "load" }); await waitLoaded(page); }
  rec(name, data) { this.records[name] = data; }
  async snap(name, page, extra = {}) {
    let text = "";
    try { text = normalizeText(await page.locator("body").innerText({ timeout: 3000 })); } catch (e) {}
    this.records[name] = {
      url: page.url().replace(this.base, ""),
      title: await page.title().catch(() => ""),
      text,
      marker: await page.evaluate(() => window.__spaMarker || null).catch(() => null),
      extra,
    };
  }
}

async function login(page, base, username, password) {
  await page.goto(base + "/login", { waitUntil: "load" });
  await page.fill("#username", username);
  await page.fill("#password", password);
  await page.click('button[type="submit"]');
  await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 });
  await waitLoaded(page);
}

async function runSide(side, browser, results) {
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: "en-US", timezoneId: "UTC" });
  const r = new Run(side, ctx, results);
  const page = await r.page();
  await login(page, r.base, A.username, A.password);
  const section = async (name, fn) => {
    try { await fn(); } catch (e) { r.records[`ERROR:${name}`] = { error: String(e.stack || e).slice(0, 1200) }; console.log(`[htmx ${side}] ERROR ${name}: ${e.message}`); }
  };

  await section("boost-history", async () => {
    await r.goto(page, "/");
    await page.evaluate(() => { window.__spaMarker = "alive"; });
    // boosted navigation to Add recipe
    await page.click('nav.top-nav a[href="/recipes/new"]');
    await page.waitForURL("**/recipes/new");
    await page.waitForTimeout(350);
    await r.snap("01-boosted-to-add", page, { markerPreserved: await page.evaluate(() => window.__spaMarker === "alive") });
    // boosted navigation to Library
    await page.click('nav.top-nav a[href="/"]');
    await page.waitForURL((u) => u.pathname === "/");
    await page.waitForTimeout(350);
    await r.snap("02-boosted-back-home", page, { markerPreserved: await page.evaluate(() => window.__spaMarker === "alive") });
    // back / forward through history
    await page.goBack();
    await page.waitForURL("**/recipes/new");
    await page.waitForTimeout(400);
    await r.snap("03-history-back", page);
    await page.goForward();
    await page.waitForURL((u) => u.pathname === "/");
    await page.waitForTimeout(400);
    await r.snap("04-history-forward", page);
    // reload loses JS marker and re-renders same page
    await page.reload({ waitUntil: "load" });
    await waitLoaded(page);
    await r.snap("05-reload", page, { markerAfterReload: await page.evaluate(() => window.__spaMarker || null) });
    await page.goBack();
    await page.waitForURL("**/recipes/new");
    await page.waitForTimeout(400);
    await r.snap("06-history-back-after-reload", page);
    await page.goForward();
    await page.waitForURL((u) => u.pathname === "/");
    await page.waitForTimeout(400);
    await r.snap("07-history-forward-after-reload", page);
  });

  await section("address-flash", async () => {
    // address bar after a boosted POST that redirects
    await r.goto(page, `/recipes/${ALICE_RECIPE}`);
    await page.click(`[data-edit-block="${blk}"]`);
    await page.waitForSelector(`#edit-${blk}:not([hidden])`);
    const form = page.locator(`#edit-${blk}`);
    await form.locator('input[name="quantity"]').fill("3");
    const waitRecipe = page.waitForResponse((res) => res.request().method() === "GET" && /\/recipes\/[0-9a-f-]+/.test(new URL(res.url()).pathname) && res.status() === 200, { timeout: 10_000 }).catch(() => null);
    await form.locator('button:has-text("Save")').click();
    await waitRecipe;
    await page.waitForTimeout(350);
    await r.snap("10-address-after-block-post", page);

    // display save: full page redirect with flash; shown once
    await r.goto(page, "/settings/display");
    await page.locator('input[name="mode"][value="colour"]').check();
    const nav = page.waitForEvent("framenavigated", { timeout: 10_000 }).catch(() => null);
    await page.click('form[action="/settings/display"] button.primary');
    await nav;
    await waitLoaded(page);
    await r.snap("11-display-flash-shown", page, { notice: await page.locator(".notice").innerText().catch(() => "") });
    await page.reload({ waitUntil: "load" });
    await waitLoaded(page);
    await r.snap("12-display-flash-gone-after-reload", page, { notice: await page.locator(".notice").count() });

    // htmx settings save notice once
    await r.goto(page, "/settings");
    await page.locator('form[action="/settings/measurements"] input[value="imperial"]').check();
    const setWait = page.waitForResponse((res) => res.request().method() === "GET" && res.url().endsWith("/settings") && res.status() === 200, { timeout: 8000 }).catch(() => null);
    await page.locator('form[action="/settings/measurements"] button.primary').click();
    await setWait;
    await page.waitForTimeout(350);
    await r.snap("13-settings-flash-shown", page, { url: page.url().replace(r.base, ""), notice: normalizeText(await page.locator("#settings-units .notice").innerText().catch(() => "")) });
    await page.reload({ waitUntil: "load" });
    await waitLoaded(page);
    await r.snap("14-settings-flash-gone-after-reload", page, { noticeCount: await page.locator("#settings-units .notice").count() });
  });

  await section("error-pages", async () => {
    await r.goto(page, "/");
    // inject a boosted link to a missing recipe and click it
    await page.evaluate(() => {
      const a = document.createElement("a");
      a.id = "bad-link";
      a.href = "/recipes/00000000-0000-0000-0000-000000000000";
      a.textContent = "Bad";
      document.body.appendChild(a);
      if (window.htmx) window.htmx.process(a);
    });
    await page.click("#bad-link");
    await page.waitForTimeout(700);
    await r.snap("20-boosted-404", page, {
      headerPresent: await page.locator("header.utility-bar").count(),
      shellText: normalizeText(await page.locator(".app-shell").innerText().catch(() => "")),
    });
    // form 400 through htmx on settings
    await r.goto(page, "/settings");
    await page.locator('form[action="/settings/measurements"] input[value="metric"]').evaluate((el) => { el.value = "bogus"; });
    const setWait = page.waitForResponse((res) => res.url().endsWith("/settings/measurements") && res.request().method() === "POST", { timeout: 8000 }).catch(() => null);
    await page.locator('form[action="/settings/measurements"] button.primary').click();
    await setWait;
    await page.waitForTimeout(500);
    await r.snap("21-htmx-400", page, {
      headerPresent: await page.locator("header.utility-bar").count(),
      shellText: normalizeText(await page.locator(".app-shell").innerText().catch(() => "")),
    });
  });

  await section("focus-scroll", async () => {
    await r.goto(page, `/recipes/${ALICE_RECIPE}`);
    // edit block open focuses first field; cancel returns focus to block link
    await page.click(`[data-edit-block="${blk}"]`);
    await page.waitForSelector(`#edit-${blk}:not([hidden])`);
    const focusOpen = await page.evaluate(() => ({ tag: document.activeElement?.tagName || "", name: document.activeElement?.getAttribute("name") || "" }));
    await page.click(`#edit-${blk} a[data-edit-cancel]`);
    await page.waitForTimeout(150);
    const focusCancel = await page.evaluate(() => ({ attr: document.activeElement?.getAttribute("data-edit-block") || "", cls: document.activeElement?.className || "" }));
    await r.rec("30-focus-edit-cancel", { focusOpen, focusCancel });

    // chat ask moves focus to the fresh question box after the swap
    const disc = page.locator(".chat-disclosure");
    if ((await disc.getAttribute("open")) === null) { await page.locator("[data-chat-toggle]").click(); await page.waitForTimeout(200); }
    await page.fill("[data-chat-question]", "How long?");
    await page.locator('form[action$="/chat"] button.primary').click();
    await page.waitForFunction(() => {
      const t = document.querySelector("[data-chat-question]");
      return t && document.activeElement === t;
    }, null, { timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(500);
    await r.rec("31-focus-after-chat-swap", {
      active: await page.evaluate(() => ({ id: document.activeElement?.id || "", name: document.activeElement?.getAttribute("name") || "" })),
      chatDisabled: await page.locator("[data-chat-question]").isDisabled().catch(() => null),
    });

    // scroll stays near the notes after a note edit swap
    await page.evaluate(() => { document.documentElement.style.scrollBehavior = "auto"; });
    const note = page.locator(".note").first();
    await note.scrollIntoViewIfNeeded();
    await page.waitForTimeout(200);
    const before = await page.evaluate(() => Math.round(window.scrollY));
    const edit = note.locator("details.note-edit");
    await edit.locator("summary").click();
    await edit.locator('textarea[name="body"]').fill("Edited while scrolled.");
    const waitRecipe = page.waitForResponse((res) => res.request().method() === "GET" && /\/recipes\/[0-9a-f-]+/.test(new URL(res.url()).pathname) && res.status() === 200, { timeout: 10_000 }).catch(() => null);
    await edit.locator('button:has-text("Save note")').click();
    await waitRecipe;
    await page.waitForTimeout(350);
    const after = await page.evaluate(() => Math.round(window.scrollY));
    await r.rec("32-scroll-after-note-swap", { beforeY: before, afterY: after, before: before > 200, after: after > 200, nearBefore: Math.abs(after - before) < 250 });
  });

  await section("double-slow", async () => {
    await r.goto(page, `/recipes/${ALICE_RECIPE}`);
    // slow POST + double click on Add ingredient
    const ingDetails = page.locator("details.add-block").filter({ hasText: "Add ingredient" });
    await ingDetails.evaluate((el) => { el.open = true; });
    await ingDetails.evaluate((el) => { el.scrollIntoView({ block: "center" }); });
    const addForm = ingDetails.locator("form");
    await addForm.locator('input[name="text"]').fill("double salt");
    await page.waitForTimeout(150);
    let posts = 0;
    await page.route("**/recipes/*/blocks", async (route) => {
      if (route.request().method() === "POST") {
        posts += 1;
        await sleep(700);
      }
      await route.continue().catch(() => {});
    }, { times: 5 });
    const waitRecipe = page.waitForResponse((res) => res.request().method() === "GET" && /\/recipes\/[0-9a-f-]+/.test(new URL(res.url()).pathname) && res.status() === 200, { timeout: 12_000 }).catch(() => null);
    const btn = addForm.locator('button.primary');
    await btn.scrollIntoViewIfNeeded();
    await page.waitForTimeout(120);
    const box = await btn.boundingBox();
    if (box) await page.mouse.dblclick(box.x + box.width / 2, box.y + box.height / 2, { delay: 30 });
    else await btn.dblclick().catch(() => {});
    await page.waitForTimeout(200);
    const pending = await btn.evaluate((b) => ({ disabled: b.disabled, text: b.textContent.trim() })).catch(() => null);
    await waitRecipe;
    await page.waitForTimeout(450);
    await page.unroute("**/recipes/*/blocks");
    const doubleCount = await page.locator('.ingredient-row', { hasText: "double salt" }).count();
    await r.rec("40-double-click-slow", { posts, pending, doubleCount });

    // slow boosted navigation indicator
    await r.goto(page, "/");
    await page.route("**/recipes/new", async (route) => { await sleep(800); await route.continue().catch(() => {}); }, { times: 1 });
    const navWait = page.waitForURL("**/recipes/new", { timeout: 8000 }).catch(() => null);
    await page.click('nav.top-nav a[href="/recipes/new"]');
    await page.waitForTimeout(200);
    const during = await page.evaluate(() => ({
      bodyClass: document.body.className,
      busy: !!document.querySelector("body.htmx-request, .htmx-request"),
      oldHeading: document.querySelector("h1")?.textContent || "",
    }));
    await navWait;
    await page.waitForTimeout(300);
    await page.unroute("**/recipes/new");
    await r.rec("41-slow-navigation", { during, afterUrl: page.url().replace(r.base, ""), afterH1: await page.locator("h1").first().textContent().catch(() => "") });
  });

  await section("connection-lost-import", async () => {
    await stubControl(side, "hold", { server: "http:8081" });
    await r.goto(page, "/recipes/new");
    await page.fill("#recipe-prompt", `Use salted butter ${REEL}`);
    await page.click("[data-add-submit]");
    await page.waitForURL(/\/ai\/import\//, { timeout: 15_000 });
    await page.waitForTimeout(500);
    await ctx.setOffline(true);
    await page.waitForFunction(() => (document.querySelector("[data-import-heading]")?.textContent || "").includes("stopped"), null, { timeout: 25_000 });
    const lost = await page.evaluate(() => ({
      heading: document.querySelector("[data-import-heading]")?.textContent.trim() || "",
      copy: document.querySelector("[data-import-progress-copy]")?.textContent.trim() || "",
      error: document.querySelector("[data-import-error]")?.textContent.trim() || "",
      errorHidden: document.querySelector("[data-import-error]")?.hidden,
      retryHidden: document.querySelector("[data-import-retry]")?.hidden,
      status: document.querySelector("[data-import-status]")?.textContent.trim() || "",
    }));
    await r.rec("50-import-connection-lost", lost);
    await ctx.setOffline(false);
    await stubControl(side, "release", { server: "http:8081" });
    await page.reload({ waitUntil: "load" });
    await waitLoaded(page);
    await page.waitForFunction(() => {
      const h = document.querySelector("[data-import-heading]")?.textContent || "";
      return h.includes("ready") || h.includes("stopped");
    }, null, { timeout: 30_000 });
    await page.waitForTimeout(300);
    const recovered = await page.evaluate(() => ({
      heading: document.querySelector("[data-import-heading]")?.textContent.trim() || "",
      copy: document.querySelector("[data-import-progress-copy]")?.textContent.trim() || "",
      hasDraft: !!document.querySelector("[data-import-draft]:not([href='#'])"),
    }));
    await r.rec("51-import-after-reconnect", recovered);
  });

  await ctx.close();
  return { records: r.records, logs: r.logs, dialogs: r.dialogs };
}

function compareMap(results, key, rust, blood) {
  if (!rust && !blood) return;
  if (!rust || !blood) {
    results.add({ name: `htmx:${key}`, equal: false, detail: `only ${rust ? "rust" : "blood"}` });
    return;
  }
  if (rust.error || blood.error) {
    results.add({ name: `htmx:${key}`, equal: !rust.error && !blood.error || (rust.error && blood.error && rust.error === blood.error), detail: `rust=${rust.error || "ok"} blood=${blood.error || "ok"}` });
    return;
  }
  const a = JSON.stringify(rust, Object.keys(rust).sort());
  const b = JSON.stringify(blood, Object.keys(blood).sort());
  const diff = firstDiff(JSON.stringify(rust, null, 2), JSON.stringify(blood, null, 2));
  results.add({
    name: `htmx:${key}`, equal: a === b,
    detail: a === b ? undefined : `rust=${JSON.stringify(rust)} blood=${JSON.stringify(blood)}`,
  });
  if (a !== b) {
    const dir = path.join(results.dir, "diffs");
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, `${sanitize(key)}__rust.json`), JSON.stringify(rust, null, 2));
    fs.writeFileSync(path.join(dir, `${sanitize(key)}__blood.json`), JSON.stringify(blood, null, 2));
  }
}

async function main() {
  const results = new Results("htmx");
  const browser = await launchBrowser("chromium");
  const rust = await runSide("rust", browser, results);
  fs.writeFileSync(path.join(results.dir, "rust-records.json"), JSON.stringify(rust, null, 2));
  const blood = await runSide("blood", browser, results);
  fs.writeFileSync(path.join(results.dir, "blood-records.json"), JSON.stringify(blood, null, 2));
  const keys = new Set([...Object.keys(rust.records), ...Object.keys(blood.records)]);
  for (const k of [...keys].sort()) compareMap(results, k, rust.records[k], blood.records[k]);
  const cleanLogs = (l) => ({ console: l.console, pageerror: l.pageerror, bad: l.bad });
  results.add({
    name: "htmx:console-errors", equal: JSON.stringify(cleanLogs(rust.logs)) === JSON.stringify(cleanLogs(blood.logs)),
    detail: `rust=${JSON.stringify(cleanLogs(rust.logs))} blood=${JSON.stringify(cleanLogs(blood.logs))}`,
  });
  await browser.close();
  results.finish({ keys: keys.size });
}

main().catch((e) => { console.error(e); process.exit(1); });
