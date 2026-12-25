// Cross-browser smoke parity in Firefox and WebKit (Chromium has its own
// full matrix): core pages at desktop and phone widths, console errors and
// failed requests, plus live search, block edit/cancel, chat and settings.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A, ALICE_RECIPE, BLOCK_ING_0, REEL,
  Results, launchBrowser, normalizeHtml, normalizeText, firstDiff, waitLoaded, sleep, comparePngBuffers, screenshot, settlePage,
} from "./common.mjs";

async function runEngine(engine, results) {
  const browser = await launchBrowser(engine);
  const sides = {};
  for (const side of ["rust", "blood"]) {
    const base = SIDES[side].base;
    const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: "en-US", timezoneId: "UTC", reducedMotion: "reduce" });
    const page = await ctx.newPage();
    page.setDefaultTimeout(15_000);
    const logs = { console: [], pageerror: [], failed: [], bad: [] };
    page.on("console", (m) => { if (m.type() === "error") logs.console.push(m.text()); });
    page.on("pageerror", (e) => logs.pageerror.push(String(e.message || e)));
    page.on("requestfailed", (r) => logs.failed.push(`${r.method()} ${r.url()} ${r.failure()?.errorText || ""}`));
    page.on("response", (r) => { if (r.status() >= 400) logs.bad.push(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`); });
    const records = {};
    const pngs = {};
    const snap = async (name, extra = {}) => {
      records[name] = {
        url: normalizeHtml(page.url().replace(base, "")),
        title: await page.title(),
        html: normalizeHtml(await page.content()),
        text: normalizeText(await page.locator("body").innerText().catch(() => "")),
        extra,
      };
    };
    const shot = async (name) => { try { pngs[name] = await screenshot(page); } catch (e) { pngs[name] = Buffer.alloc(0); } };
    try {
      // login page and sign in
      await page.goto(base + "/login", { waitUntil: "load" });
      await waitLoaded(page);
      await page.fill("#username", A.username);
      await page.fill("#password", "wrong-password");
      await page.click('button[type="submit"]');
      await waitLoaded(page);
      await snap("login-wrong");
      await page.fill("#username", A.username);
      await page.fill("#password", A.password);
      await page.click('button[type="submit"]');
      await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
      await waitLoaded(page);

      const pages = [
        ["home", "/"],
        ["home-search", "/?q=toast"],
        ["home-folder", "/?folder=breakfast"],
        ["add-recipe", "/recipes/new"],
        ["recipe", `/recipes/${ALICE_RECIPE}`],
        ["recipe-chart", `/recipes/${ALICE_RECIPE}?view=chart`],
        ["recipe-version", `/recipes/${ALICE_RECIPE}/versions/1`],
        ["recipe-delete", `/recipes/${ALICE_RECIPE}/delete`],
        ["settings", "/settings"],
        ["settings-display", "/settings/display"],
        ["settings-library-data", "/settings/library-data"],
        ["onboarding", "/onboarding"],
        ["onboarding-key", "/onboarding/api-key"],
        ["login-page", "/login"],
      ];
      for (const [name, p] of pages) {
        await page.goto(base + p, { waitUntil: "load" });
        await waitLoaded(page);
        await settlePage(page);
        await snap(`page:${name}`);
        if (["home", "recipe", "recipe-chart", "add-recipe", "settings", "onboarding"].includes(name)) await shot(`1280-${name}`);
        if (p === "/login") break;
      }
      // phone width core pages
      await page.setViewportSize({ width: 390, height: 844 });
      for (const [name, p] of [["home", "/"], ["recipe", `/recipes/${ALICE_RECIPE}`], ["add-recipe", "/recipes/new"], ["settings", "/settings"]]) {
        await page.goto(base + p, { waitUntil: "load" });
        await waitLoaded(page);
        await settlePage(page);
        await snap(`390:${name}`);
        await shot(`390-${name}`);
      }
      await page.setViewportSize({ width: 1280, height: 900 });

      // live search
      await page.goto(base + "/", { waitUntil: "load" });
      await waitLoaded(page);
      await page.locator("#search-q").type("toast", { delay: 50 });
      await page.waitForFunction(() => (document.querySelector("#search-title h1")?.textContent || "").includes("Results for"), null, { timeout: 8000 });
      await page.waitForTimeout(200);
      await snap("search-live");

      // edit block open/cancel and save
      await page.goto(base + `/recipes/${ALICE_RECIPE}`, { waitUntil: "load" });
      await waitLoaded(page);
      await page.click(`[data-edit-block="${BLOCK_ING_0}"]`);
      await page.waitForSelector(`#edit-${BLOCK_ING_0}:not([hidden])`);
      records["edit-focus"] = { extra: { focused: await page.evaluate(() => document.activeElement?.getAttribute("name") || "") } };
      await page.click(`#edit-${BLOCK_ING_0} a[data-edit-cancel]`);
      await page.waitForTimeout(100);
      records["edit-cancel"] = { extra: { active: await page.evaluate(() => document.activeElement?.getAttribute("data-edit-block") || "") } };

      // chat ask (stub returns immediately)
      const disc = page.locator(".chat-disclosure");
      if ((await disc.getAttribute("open")) === null) { await page.locator("[data-chat-toggle]").click(); await page.waitForTimeout(150); }
      await page.fill("[data-chat-question]", "How long should I toast it?");
      await page.locator('form[action$="/chat"] button.primary').click();
      await page.waitForFunction(() => !!document.querySelector(".chat-answer .chat-bubble:not(.is-pending):not(.is-failed)"), null, { timeout: 12_000 }).catch(() => {});
      await page.waitForTimeout(300);
      await snap("chat-answer");

      // settings units save via htmx
      await page.goto(base + "/settings", { waitUntil: "load" });
      await waitLoaded(page);
      await page.locator('form[action="/settings/measurements"] input[value="imperial"]').check();
      const waitSet = page.waitForResponse((r) => r.request().method() === "GET" && r.url().endsWith("/settings") && r.status() === 200, { timeout: 8000 }).catch(() => null);
      await page.locator('form[action="/settings/measurements"] button.primary').click();
      await waitSet;
      await page.waitForTimeout(300);
      await snap("settings-units-saved");
    } catch (e) {
      records["ERROR"] = { error: String(e.stack || e).slice(0, 1000) };
      console.log(`[browsers ${engine}/${side}] ERROR: ${e.message}`);
    }
    await ctx.close();
    sides[side] = { records, logs, pngs };
  }
  await browser.close();

  const rust = sides.rust, blood = sides.blood;
  for (const key of [...new Set([...Object.keys(rust.records), ...Object.keys(blood.records)])].sort()) {
    const r = rust.records[key], b = blood.records[key];
    if (!r || !b) { results.add({ name: `${engine}:${key}`, equal: false, detail: `only ${r ? "rust" : "blood"}` }); continue; }
    if (r.error || b.error) { results.add({ name: `${engine}:${key}`, equal: false, detail: `rust=${r.error || "ok"} blood=${b.error || "ok"}` }); continue; }
    const diffs = [];
    for (const f of ["url", "title", "html", "text"]) {
      if ((r[f] ?? "") !== (b[f] ?? "")) {
        const d = firstDiff(r[f] ?? "", b[f] ?? "");
        diffs.push(`${f} differs at ${d?.at}: rust="…${d?.a}…" blood="…${d?.b}…"`);
      }
    }
    if (JSON.stringify(r.extra ?? {}) !== JSON.stringify(b.extra ?? {})) diffs.push(`extra rust=${JSON.stringify(r.extra)} blood=${JSON.stringify(b.extra)}`);
    results.add({ name: `${engine}:${key}`, equal: diffs.length === 0, page: key, detail: diffs.join(" | ") });
  }
  for (const name of new Set([...Object.keys(rust.pngs), ...Object.keys(blood.pngs)])) {
    const r = rust.pngs[name], b = blood.pngs[name];
    if (!r || !b) { results.add({ name: `${engine}-shot:${name}`, equal: false, detail: "one side missing" }); continue; }
    const cmp = comparePngBuffers(r, b, `${engine}-${name}`, { dir: path.join(results.dir, "diffs") });
    results.add({ name: `${engine}-shot:${name}`, equal: cmp.equal, detail: cmp.equal ? undefined : `pixels ${cmp.pixels}/${cmp.total} bbox ${JSON.stringify(cmp.bbox)}`, files: cmp.files });
  }
  const cleanLogs = (l) => ({
    console: l.console,
    pageerror: l.pageerror,
    bad: l.bad,
    failed: l.failed.filter((x) => !/ERR_ABORTED|NS_BINDING_ABORTED/.test(x)),
  });
  results.add({ name: `${engine}:logs`, equal: JSON.stringify(cleanLogs(rust.logs)) === JSON.stringify(cleanLogs(blood.logs)), detail: `rust=${JSON.stringify(cleanLogs(rust.logs))} blood=${JSON.stringify(cleanLogs(blood.logs))}` });
}

async function main() {
  const results = new Results("browsers");
  await runEngine("firefox", results);
  await runEngine("webkit", results);
  results.finish({});
}

main().catch((e) => { console.error(e); process.exit(1); });
