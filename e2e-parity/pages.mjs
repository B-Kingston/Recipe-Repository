// Screenshot + DOM + console + failed-request + axe crawl over every page a
// person can open, on Rust main and Blood blood-join, at 1280/820/390 px,
// colour and e-ink, JavaScript on and off.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A, B, C, ALICE_RECIPE, BOB_RECIPE, ALICE_DRAFT, ALICE_ENDPOINT, VERSION_1,
  BLOCK_ING_0, BLOCK_ING_1, BLOCK_STEP_0, INVITE_CAROL, REEL,
  Results, launchBrowser, prepareSideState, settlePage, screenshot, comparePngBuffers, maskPngRects,
  normalizeHtml, firstDiff, runAxe, axeSummary, waitLoaded, browserContextOptions, sleep, sanitize,
} from "./common.mjs";

const KEEP_PAGES = new Set([
  "home", "home-search", "home-folder", "recipe", "recipe-chart", "recipe-chart-step",
  "recipe-edit-block", "recipe-edit-meta", "recipe-version-1", "recipe-delete", "draft",
  "draft-thumbs", "import-done", "import-failed", "settings", "settings-password",
  "settings-display", "settings-library-data", "settings-media-debug", "settings-media-debug-run",
  "onboarding", "onboarding-api-key", "login", "invite", "reset-expired", "error-404",
  "shared-recipe", "bob-home", "accounts-new", "add-recipe", "recipe-serves-4",
]);

function pageSpecs(st) {
  const publicPages = [
    { name: "login", url: "/login", as: "guest" },
    { name: "forgot-404", url: "/forgot", as: "guest" },
    { name: "reset-expired", url: "/reset/not-a-token", as: "guest" },
    { name: "verify-expired", url: "/email/verify/not-a-token", as: "guest" },
    { name: "invite", url: `/invites/${INVITE_CAROL}`, as: "guest" },
    { name: "invite-gone", url: "/invites/not-a-real-token", as: "guest" },
    { name: "error-404", url: "/this-page-does-not-exist", as: "guest" },
  ];
  const alicePages = [
    { name: "home", url: "/" },
    { name: "home-search", url: "/?q=toast" },
    { name: "home-search-empty", url: "/?q=zzzz" },
    { name: "home-folder", url: "/?folder=breakfast" },
    { name: "add-recipe", url: "/recipes/new" },
    { name: "ai-generate", url: "/ai/generate" },
    { name: "recipe", url: `/recipes/${ALICE_RECIPE}` },
    { name: "recipe-serves-4", url: `/recipes/${ALICE_RECIPE}?serves=4` },
    { name: "recipe-chart", url: `/recipes/${ALICE_RECIPE}?view=chart` },
    { name: "recipe-chart-step", url: `/recipes/${ALICE_RECIPE}?view=chart&step=1` },
    { name: "recipe-edit-meta", url: `/recipes/${ALICE_RECIPE}?edit_meta=1` },
    { name: "recipe-edit-block", url: `/recipes/${ALICE_RECIPE}?edit=${BLOCK_ING_0}` },
    { name: "recipe-edit-step", url: `/recipes/${ALICE_RECIPE}?edit=${BLOCK_STEP_0}` },
    { name: "recipe-version-1", url: `/recipes/${ALICE_RECIPE}/versions/1` },
    { name: "recipe-delete", url: `/recipes/${ALICE_RECIPE}/delete` },
    { name: "recipe-chat-get", url: `/recipes/${ALICE_RECIPE}/chat` },
    { name: "recipe-404", url: "/recipes/00000000-0000-0000-0000-000000000000" },
    { name: "draft", url: `/ai/drafts/${ALICE_DRAFT}` },
    { name: "draft-thumbs", url: `/ai/drafts/${st.importDraft}` },
    { name: "import-done", url: `/ai/import/${st.importRun}` },
    { name: "import-failed", url: `/ai/import/${st.failedRun}` },
    { name: "settings", url: "/settings" },
    { name: "settings-password", url: "/settings/password" },
    { name: "settings-delete-account", url: "/settings/delete-account" },
    { name: "settings-display", url: "/settings/display" },
    { name: "settings-library-data", url: "/settings/library-data" },
    { name: "settings-media-debug", url: "/settings/media-debug", mask: [".run-list strong a"] },
    { name: "settings-media-debug-run", url: `/settings/media-debug/${st.debugRun}`, mask: [".deck .muted"] },
    { name: "settings-email-404", url: "/settings/email" },
    { name: "onboarding", url: "/onboarding" },
    { name: "onboarding-api-key", url: "/onboarding/api-key" },
    { name: "accounts-new", url: "/accounts/new" },
    { name: "healthz", url: "/healthz", as: "guest" },
  ];
  const bobPages = [
    { name: "bob-home", url: "/", as: "bob" },
    { name: "shared-recipe", url: `/recipes/${ALICE_RECIPE}`, as: "bob" },
    { name: "bob-recipe", url: `/recipes/${BOB_RECIPE}`, as: "bob" },
    { name: "bob-settings", url: "/settings", as: "bob" },
    { name: "bob-onboarding", url: "/onboarding", as: "bob" },
  ];
  return [...publicPages, ...alicePages, ...bobPages];
}

async function capturePage(context, base, spec, jsOn = true) {
  const page = await context.newPage();
  const log = { console: [], pageerror: [], failed: [], bad: [], requests: 0 };
  page.on("console", (msg) => { if (msg.type() === "error") log.console.push(msg.text()); });
  page.on("pageerror", (err) => log.pageerror.push(String(err.message || err)));
  page.on("requestfailed", (req) => log.failed.push(`${req.method()} ${req.url()} ${req.failure()?.errorText || ""}`.trim()));
  page.on("response", (res) => { if (res.status() >= 400) log.bad.push(`${res.status()} ${res.request().method()} ${new URL(res.url()).pathname}`); });
  page.on("request", () => { log.requests += 1; });
  let status = 0;
  let finalUrl = "";
  try {
    const response = await page.goto(base + spec.url, { waitUntil: "load", timeout: 30_000 });
    status = response ? response.status() : 0;
    finalUrl = normalizeHtml(page.url().replace(base, ""));
    await waitLoaded(page);
    await settlePage(page, { js: jsOn });
  } catch (e) {
    log.pageerror.push(`NAVIGATION: ${e.message}`);
    finalUrl = page.url().replace(base, "");
  }
  const html = normalizeHtml(await page.content().catch(() => ""));
  let maskBoxes = [];
  if (spec.mask && spec.mask.length) {
    if (jsOn) {
      const css = spec.mask.map((sel) => `${sel}{visibility:hidden !important}`).join("\n");
      await page.addStyleTag({ content: css }).catch(() => {});
      await page.waitForTimeout(30);
    } else {
      for (const sel of spec.mask) {
        const box = await page.locator(sel).first().boundingBox().catch(() => null);
        if (box) maskBoxes.push(box);
      }
    }
  }
  let png = await screenshot(page).catch(() => Buffer.alloc(0));
  if (!jsOn && maskBoxes.length) png = maskPngRects(png, maskBoxes);
  let axe = null;
  if (spec.axe) {
    try { axe = await runAxe(page); } catch (e) { axe = [{ id: "axe-error", impact: "none", help: String(e.message), nodes: [] }]; }
  }
  await page.close();
  return { status, finalUrl, html, png, log, axe };
}

async function main() {
  const results = new Results("pages");
  const browser = await launchBrowser("chromium");
  const states = { rust: await prepareSideState("rust"), blood: await prepareSideState("blood") };
  console.log("[pages] state prepared (imports + media debug)");
  const axeData = {};

  // Contexts are kept across pages for one variant; create one per side and role.
  const variants = [];
  for (const js of [true, false]) for (const display of ["colour", "eink"]) for (const width of [1280, 820, 390]) variants.push({ js, display, width });
  const filter = process.env.PAGE_FILTER ? new RegExp(process.env.PAGE_FILTER) : null;

  const makeContext = async (side, role, variant) => {
    const state = role === "guest" ? undefined : role === "bob" ? states[side].bobState : states[side].aliceState;
    const ctx = await browser.newContext(browserContextOptions({ width: variant.width, height: 900, js: variant.js, storageState: state }));
    await ctx.addCookies([{ name: "recipe_display", value: variant.display, url: SIDES[side].base }]);
    if (variant.js) {
      await ctx.addInitScript(() => {
        const fixed = 1798113600000; // 2026-12-24T12:00:00Z: keeps the chart timer deterministic
        const RealDate = Date;
        function FakeDate(...args) {
          if (!(this instanceof FakeDate)) return new RealDate(fixed).toString();
          if (args.length === 0) return new RealDate(fixed);
          return new RealDate(...args);
        }
        FakeDate.prototype = RealDate.prototype;
        FakeDate.now = () => fixed;
        FakeDate.parse = RealDate.parse;
        FakeDate.UTC = RealDate.UTC;
        window.Date = FakeDate;
      });
    }
    return ctx;
  };

  for (const variant of variants) {
    const variantLabel = `${variant.width}w-${variant.display}-js-${variant.js ? "on" : "off"}`;
    if (filter && !filter.test(variantLabel)) continue;
    const ctx = {};
    for (const side of ["rust", "blood"]) {
      ctx[side] = {
        guest: await makeContext(side, "guest", variant),
        alice: await makeContext(side, "alice", variant),
        bob: await makeContext(side, "bob", variant),
      };
    }
    const specsBySide = { rust: pageSpecs(states.rust), blood: pageSpecs(states.blood) };
    const count = specsBySide.rust.length;
    for (let i = 0; i < count; i += 1) {
      const specR = specsBySide.rust[i];
      const specB = specsBySide.blood[i];
      const doAxe = variant.js && variant.display === "colour" && (variant.width === 1280 || variant.width === 390) && !["healthz", "ai-generate"].includes(specR.name);
      const specR2 = { ...specR, axe: doAxe };
      const specB2 = { ...specB, axe: doAxe };
      const role = specR.as || "alice";
      fs.appendFileSync(path.join(results.dir, "progress.log"), `${variantLabel} ${specR.name} rust\n`);
      const r = await capturePage(ctx.rust[role], SIDES.rust.base, specR2, variant.js);
      fs.appendFileSync(path.join(results.dir, "progress.log"), `${variantLabel} ${specR.name} blood\n`);
      const b = await capturePage(ctx.blood[role], SIDES.blood.base, specB2, variant.js);
      const label = `${specR.name}__${variantLabel}`;
      const keep = KEEP_PAGES.has(specR.name) && variant.width === 1280 && variant.display === "colour" && variant.js;
      const pixel = comparePngBuffers(r.png, b.png, label, {
        dir: keep ? path.join(results.dir, "keeps") : path.join(results.dir, "diffs"),
        saveEqual: keep,
      });
      // For non-kept equal pages do not keep images; still record the hashes.
      const domEqual = r.html === b.html;
      const statusEqual = r.status === b.status;
      const urlEqual = r.finalUrl === b.finalUrl;
      const consoleEqual = JSON.stringify(r.log.console) === JSON.stringify(b.log.console);
      const pageerrorEqual = JSON.stringify(r.log.pageerror) === JSON.stringify(b.log.pageerror);
      const failedEqual = JSON.stringify(r.log.failed) === JSON.stringify(b.log.failed);
      const badEqual = JSON.stringify(r.log.bad) === JSON.stringify(b.log.bad);
      const equal = pixel.equal && domEqual && statusEqual && urlEqual && consoleEqual && pageerrorEqual && failedEqual && badEqual;
      const detailParts = [];
      if (!statusEqual) detailParts.push(`status ${r.status} vs ${b.status}`);
      if (!urlEqual) detailParts.push(`url ${r.finalUrl} vs ${b.finalUrl}`);
      if (!domEqual) {
        const d = firstDiff(r.html, b.html);
        detailParts.push(`DOM differs at ${d.at} (${r.html.length} vs ${b.html.length}): rust="…${d.a}…" blood="…${d.b}…"`);
      }
      if (!pixel.equal) detailParts.push(`pixels ${pixel.pixels}/${pixel.total} (${(pixel.ratio * 100).toFixed(3)}%) bbox ${JSON.stringify(pixel.bbox)} size ${pixel.width}x${pixel.height}${pixel.sizeDiff ? ` vs ${pixel.widthB}x${pixel.heightB}` : ""}`);
      if (!consoleEqual) detailParts.push(`console rust=${JSON.stringify(r.log.console)} blood=${JSON.stringify(b.log.console)}`);
      if (!pageerrorEqual) detailParts.push(`pageerror rust=${JSON.stringify(r.log.pageerror)} blood=${JSON.stringify(b.log.pageerror)}`);
      if (!failedEqual) detailParts.push(`failed rust=${JSON.stringify(r.log.failed)} blood=${JSON.stringify(b.log.failed)}`);
      if (!badEqual) detailParts.push(`bad responses rust=${JSON.stringify(r.log.bad)} blood=${JSON.stringify(b.log.bad)}`);
      if (!equal) results.add({
        name: `page:${specR.name}`, variant: variantLabel, equal: false,
        page: specR.name, url: specR.url, statusRust: r.status, statusBlood: b.status,
        domEqual, pixel, consoleEqual, pageerrorEqual, failedEqual, badEqual, statusEqual, urlEqual,
        detail: detailParts.join(" | "),
        files: pixel.files,
      });
      else results.add({ name: `page:${specR.name}`, variant: variantLabel, equal: true, page: specR.name, pixel, domEqual, htmlSha: pixel.exactBytes ? undefined : undefined });
      if (doAxe) {
        const key = `${specR.name}@${variant.width}`;
        axeData[key] = { page: specR.name, width: variant.width, rust: r.axe, blood: b.axe };
        results.add({
          name: `axe:${specR.name}`, variant: `${variant.width}w`, equal: true, type: "axe",
          rustCount: r.axe.length, bloodCount: b.axe.length,
          rust: axeSummary(r.axe), blood: axeSummary(b.axe),
        });
      }
    }
    for (const side of ["rust", "blood"]) for (const role of ["guest", "alice", "bob"]) await ctx[side][role].close();
    console.log(`[pages] ${variantLabel} done`);
  }

  // Dark-mode existence check: prefers-color-scheme dark vs light on the main pages.
  const darkCheck = {};
  for (const side of ["rust", "blood"]) {
    for (const [p, role] of [["/", "alice"], [`/recipes/${ALICE_RECIPE}`, "alice"], ["/settings", "alice"], ["/login", "guest"]]) {
      const mk = async (scheme) => {
        const storageState = role === "guest" ? undefined : states[side].aliceState;
        const c = await browser.newContext(browserContextOptions({ width: 1280, height: 900, js: true, colorScheme: scheme, storageState }));
        await c.addCookies([{ name: "recipe_display", value: "colour", url: SIDES[side].base }]);
        return c;
      };
      const cL = await mk("light");
      const cD = await mk("dark");
      const pageL = await cL.newPage();
      await pageL.goto(SIDES[side].base + p, { waitUntil: "load" }); await waitLoaded(pageL); await settlePage(pageL);
      const pngL = await screenshot(pageL);
      await pageL.close(); await cL.close();
      const pageD = await cD.newPage();
      await pageD.goto(SIDES[side].base + p, { waitUntil: "load" }); await waitLoaded(pageD); await settlePage(pageD);
      const pngD = await screenshot(pageD);
      await pageD.close(); await cD.close();
      darkCheck[`${side}:${p}`] = comparePngBuffers(pngL, pngD, `dark-${side}-${sanitize(p)}`);
    }
  }
  results.add({
    name: "dark-mode", equal: true, type: "dark-check",
    detail: Object.entries(darkCheck).map(([k, v]) => `${k}:${v.equal ? "same" : "differs"}`).join(", "),
    raw: darkCheck,
  });

  fs.writeFileSync(path.join(results.dir, "axe.json"), JSON.stringify(axeData, null, 2));
  await browser.close();
  results.finish({ pages: pageSpecs(states.rust).length, variants: variants.length });
}

main().catch((e) => { console.error(e); process.exit(1); });
