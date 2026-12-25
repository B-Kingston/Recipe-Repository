// Behaviour parity: the same browser script against Rust main and Blood
// blood-join on fresh copies of the parity seed database. Every milestone is
// captured as URL/title/HTML/text and compared between the two sides.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A, B, C, ALICE_RECIPE, BOB_RECIPE, ALICE_DRAFT, ALICE_ENDPOINT, VERSION_1, VERSION_2,
  BLOCK_ING_0, BLOCK_ING_1, BLOCK_STEP_0, BLOCK_STEP_1, SAMPLE_JPG, REEL, BROKEN_REEL,
  Results, launchBrowser, normalizeHtml, normalizeText, firstDiff, waitLoaded, stubControl, sleep,
  waitFor, htmlToText, sanitize,
} from "./common.mjs";

class Flow {
  constructor(side, context, results) {
    this.side = side;
    this.base = SIDES[side].base;
    this.ctx = context;
    this.results = results;
    this.records = {};
    this.dialogs = [];
    this.logs = { console: [], pageerror: [], failed: [], bad: [] };
    this.ids = {};
    this.ctx.on("page", (p) => this.hook(p));
  }
  hook(page) {
    page.on("console", (m) => { if (m.type() === "error") this.logs.console.push(m.text()); });
    page.on("pageerror", (e) => this.logs.pageerror.push(String(e.message || e)));
    page.on("requestfailed", (r) => this.logs.failed.push(`${r.method()} ${r.url()} ${r.failure()?.errorText || ""}`));
    page.on("response", (r) => { if (r.status() >= 400) this.logs.bad.push(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}${new URL(r.url()).search}`); });
    page.on("dialog", async (d) => {
      this.dialogs.push({ type: d.type(), message: d.message() });
      try { await d.accept(); } catch (e) {}
    });
  }
  async page() {
    const p = await this.ctx.newPage();
    this.hook(p);
    p.setDefaultTimeout(15_000);
    return p;
  }
  async goto(page, pathname) {
    const resp = await page.goto(this.base + pathname, { waitUntil: "load" });
    await waitLoaded(page);
    return resp;
  }
  async snap(name, page, extra = {}) {
    const html = normalizeHtml(await page.content());
    let text = "";
    try { text = normalizeText(await page.locator("body").innerText({ timeout: 3000 })); } catch (e) { text = normalizeText(htmlToText(html)); }
    this.records[name] = {
      url: normalizeHtml(page.url().replace(this.base, "")),
      title: await page.title().catch(() => ""),
      html, text, extra,
    };
  }
  async note(name, value) {
    this.records[name] = { extra: { value } };
  }
}

async function submitAndWait(page, submit, waitForFn, label = "submit") {
  await submit();
  if (waitForFn) await waitForFn();
  else await sleep(350);
}

/** Run an action that ends in a boosted/htmx GET of a recipe page (the body
 * is swapped in place, no document navigation), then let scripts wire it. */
async function recipeAct(page, action, timeout = 10_000) {
  const wait = page.waitForResponse((r) => r.request().method() === "GET" && /\/recipes\/[0-9a-f-]+/.test(new URL(r.url()).pathname) && r.status() === 200, { timeout }).catch(() => null);
  await action();
  await wait;
  await sleep(260);
}

/** Run a boosted form that answers with a 303 to a GET page; waits for the GET
 * response and the swap. */
async function getAct(page, action, urlMatches, timeout = 10_000) {
  const wait = page.waitForResponse((r) => r.request().method() === "GET" && urlMatches(r.url()) && r.status() === 200, { timeout }).catch(() => null);
  await action();
  await wait;
  await sleep(300);
}

/** Run a form/fragment action that answers directly with 200 HTML. */
async function postAct(page, action, timeout = 10_000) {
  const wait = page.waitForResponse((r) => r.request().method() === "POST" && r.status() === 200, { timeout }).catch(() => null);
  await action();
  await wait;
  await sleep(450);
}

/** A Settings htmx form: POST -> 303 -> GET /settings (selected #settings). */
async function settingsAct(page, action, timeout = 12_000) {
  const wait = page.waitForResponse((r) => r.request().method() === "GET" && new URL(r.url()).pathname === "/settings" && r.status() === 200, { timeout }).catch(() => null);
  await action();
  await wait;
  await sleep(320);
}

/** A full-page form POST (hx-boost=false): waits for the POST answer and the
 * document that follows it. */
async function fullPost(page, action, urlPart, timeout = 15_000, after = 900) {
  const wait = page.waitForResponse((r) => r.request().method() === "POST" && r.url().includes(urlPart), { timeout }).catch(() => null);
  await action();
  await wait;
  await sleep(after);
  await page.waitForLoadState("load").catch(() => {});
}

async function runSide(side, browser, results) {
  const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, acceptDownloads: true, locale: "en-US", timezoneId: "UTC" });
  const f = new Flow(side, context, results);
  const base = SIDES[side].base;

  const section = async (name, fn) => {
    try {
      await fn();
    } catch (e) {
      f.records[`ERROR:${name}`] = { error: String(e.stack || e).slice(0, 1200) };
      console.log(`[behaviour ${side}] ERROR in ${name}: ${e.message}`);
    }
  };

  // ---------------------------------------------------------------- auth/accounts
  await section("auth", async () => {
    let page = await f.page();
    await f.goto(page, "/login");
    await f.snap("01-login-page", page);
    await page.fill("#username", "alice");
    await page.fill("#password", "wrong-password");
    await page.click('button[type="submit"]');
    await waitLoaded(page);
    await f.snap("02-login-wrong-password", page);
    await page.fill("#username", "alice");
    await page.fill("#password", A.password);
    await page.click('button[type="submit"]');
    await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(page);
    await f.snap("03-login-alice-home", page);

    // account menu
    await page.click("[data-account-menu] summary");
    await f.snap("04-account-menu", page);
    // create Dave through the account menu link
    await page.click('a[href="/accounts/new"]');
    await page.waitForURL("**/accounts/new");
    await waitLoaded(page);
    await f.snap("05-account-new-page", page);
    await page.fill("#username", "dave");
    await page.fill("#password", "dave-pass-1234");
    await page.fill("#confirm_password", "dave-pass-1234");
    const createWait = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith("/accounts/new"), { timeout: 10_000 }).catch(() => null);
    await page.click('form[action="/accounts/new"] button[type="submit"]');
    await createWait;
    await page.waitForTimeout(900);
    await waitLoaded(page);
    await f.snap("06-created-dave", page);
    if (page.url().includes("/onboarding")) {
      await getAct(page, () => page.click('form[action="/onboarding/skip"] button'), (u) => new URL(u).pathname === "/");
      await f.snap("06b-dave-onboarding-skipped", page);
    }
    // switch back to alice
    await page.click("[data-account-menu] summary");
    await fullPost(page, () => page.click('form[action="/accounts/switch"] button:has-text("alice")'), "/accounts/switch", 10_000, 700);
    await f.snap("07-switched-to-alice", page);
    // sign in another account: bob
    await page.click("[data-account-menu] summary");
    await Promise.all([page.waitForURL("**/login"), page.click('a:has-text("Sign in to another account")')]);
    await waitLoaded(page);
    await f.snap("08-login-another-page", page);
    await page.fill("#username", "bob");
    await page.fill("#password", B.password);
    await page.click('button[type="submit"]');
    await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(page);
    await f.snap("09-signed-in-bob", page);
    // bob has no AI of his own, onboarding may appear if not completed
    if (page.url().includes("/onboarding")) {
      await getAct(page, () => page.click('form[action="/onboarding/skip"] button'), (u) => new URL(u).pathname === "/");
      await f.snap("09b-bob-onboarding-skipped", page);
    }
    // back to alice
    await page.click("[data-account-menu] summary");
    await fullPost(page, () => page.click('form[action="/accounts/switch"] button:has-text("alice")'), "/accounts/switch", 10_000, 700);
    await f.snap("10-switched-back-alice", page);
    await page.close();
  });

  // ---------------------------------------------------------------- add recipe text/link/import/draft
  await section("add-recipe", async () => {
    let page = await f.page();
    // text
    await f.goto(page, "/recipes/new");
    await f.snap("20-add-recipe-page", page);
    await page.fill("#recipe-prompt", "A quick cheese toast");
    await page.click("[data-add-submit]");
    await page.waitForURL(/\/ai\/drafts\//, { timeout: 20_000 });
    await page.waitForTimeout(450);
    f.ids.textDraft = page.url().split("/ai/drafts/")[1];
    await f.snap("21-text-draft", page);
    await page.click('form[action$="/apply"] button.primary');
    await page.waitForURL(/\/recipes\/[0-9a-f-]+$/, { timeout: 20_000 }).catch(() => {});
    await page.waitForTimeout(450);
    f.ids.textRecipe = page.url().split("/recipes/")[1];
    await f.snap("22-text-recipe-applied", page);

    // link
    await f.goto(page, "/recipes/new");
    await page.fill("#recipe-prompt", "Try this https://example.com/toast-recipe please");
    await page.waitForTimeout(150);
    await f.snap("23-add-recipe-link-slip", page);
    await page.click("[data-add-submit]");
    await page.waitForURL(/\/ai\/drafts\//, { timeout: 20_000 });
    await page.waitForTimeout(450);
    await f.snap("24-link-draft", page);
    await page.click('form[action$="/apply"] button.primary');
    await page.waitForURL(/\/recipes\/[0-9a-f-]+$/, { timeout: 20_000 }).catch(() => {});
    await page.waitForTimeout(450);
    await f.snap("25-link-recipe-applied", page);

    // video link with progress paused on held OpenAI call
    await stubControl(side, "set", { chat: "plain" });
    await stubControl(side, "hold", { server: "http:8081" });
    await f.goto(page, "/recipes/new");
    await page.fill("#recipe-prompt", `Use salted butter ${REEL}`);
    await page.click("[data-add-submit]");
    await page.waitForURL(/\/ai\/import\//, { timeout: 20_000 });
    await page.waitForTimeout(300);
    f.ids.importRun = page.url().split("/ai/import/")[1].replace(/[?#].*$/, "");
    // Let the events replay reach the held cleaner call; wait for the same
    // stable stage on both sides rather than whichever lane spoke first.
    await page.waitForFunction(() => {
      const copy = document.querySelector("[data-import-progress-copy]");
      return copy && copy.textContent.includes("Picking out the recipe");
    }, null, { timeout: 25_000 }).catch(() => {});
    await page.waitForTimeout(150);
    await f.snap("26-import-progress-running", page);
    await page.screenshot({ path: path.join(results.dir, `import-progress-${side}.png`), fullPage: false }).catch(() => {});
    await stubControl(side, "release", { server: "http:8081" });
    await page.waitForFunction(() => document.querySelector("[data-import-heading]")?.textContent.includes("ready"), null, { timeout: 30_000 });
    await f.snap("27-import-ready", page);
    await page.screenshot({ path: path.join(results.dir, `import-ready-${side}.png`), fullPage: false }).catch(() => {});
    await page.click("[data-import-draft]");
    await page.waitForURL(/\/ai\/drafts\//, { timeout: 15_000 });
    await page.waitForTimeout(450);
    f.ids.importDraft = page.url().split("/ai/drafts/")[1];
    await f.snap("28-import-draft-thumbs", page);
    // choose the second photo if there is one
    const radios = page.locator('.thumb-option input[type="radio"]');
    if (await radios.count() > 1) await radios.nth(1).check().catch(() => {});
    await f.snap("29-import-draft-chosen", page);
    await page.click('form[action$="/apply"] button.primary');
    await page.waitForURL(/\/recipes\/[0-9a-f-]+$/, { timeout: 20_000 }).catch(() => {});
    await page.waitForTimeout(450);
    f.ids.importRecipe = page.url().split("/recipes/")[1];
    await f.snap("30-import-recipe-applied", page);

    // failed import
    await f.goto(page, "/recipes/new");
    await page.fill("#recipe-prompt", BROKEN_REEL);
    await page.click("[data-add-submit]");
    await page.waitForURL(/\/ai\/import\//, { timeout: 20_000 });
    await page.waitForTimeout(300);
    await page.waitForFunction(() => {
      const h = document.querySelector("[data-import-heading]")?.textContent || "";
      return h.includes("stopped");
    }, null, { timeout: 30_000 });
    await f.snap("31-import-failed", page);

    // draft alter from the seed draft
    await f.goto(page, `/ai/drafts/${ALICE_DRAFT}`);
    await f.snap("32-seed-draft", page);
    const alter = page.locator('form[action$="/alter"]');
    const oldDraftPath = new URL(page.url()).pathname;
    await alter.locator('textarea[name="prompt"]').fill("make it sweeter");
    await alter.locator('button.primary').click();
    await page.waitForFunction((oldPath) => location.pathname !== oldPath, oldDraftPath, { timeout: 25_000 });
    await page.waitForTimeout(450);
    await f.snap("33-altered-draft", page);
    await getAct(page, () => page.click('form[action$="/cancel"] button'), (u) => new URL(u).pathname === "/recipes/new");
    await f.snap("34-draft-cancelled", page);
    await page.close();
  });

  // ---------------------------------------------------------------- edit blocks/versions/servings/chart/notes
  await section("recipe-edit", async () => {
    const page = await f.page();
    const recipeUrl = `/recipes/${ALICE_RECIPE}`;
    await f.goto(page, recipeUrl);
    await f.snap("40-recipe-initial", page);

    // edit ingredient 0
    await page.click(`[data-edit-block="${BLOCK_ING_0}"]`);
    await page.waitForSelector(`#edit-${BLOCK_ING_0}:not([hidden])`);
    const ingForm = page.locator(`#edit-${BLOCK_ING_0}`);
    await ingForm.locator('input[name="text"]').fill("2 slices sourdough");
    await ingForm.locator('input[name="quantity"]').fill("2");
    await ingForm.locator('input[name="unit"]').fill("slices");
    await ingForm.locator('input[name="optional"]').check();
    await f.snap("41-edit-ingredient-open", page);
    await recipeAct(page, () => ingForm.locator('button:has-text("Save")').click());
    await f.snap("42-ingredient-saved", page);

    // edit step 0 with step ingredients
    await page.click(`[data-edit-block="${BLOCK_STEP_0}"]`);
    await page.waitForSelector(`#edit-${BLOCK_STEP_0}:not([hidden])`);
    const stepForm = page.locator(`#edit-${BLOCK_STEP_0}`);
    await stepForm.locator('textarea[name="text"]').fill("Toast the sourdough until golden.");
    await stepForm.locator('textarea[name="step_ingredients"]').fill("2 slices sourdough\n1 tbsp butter");
    await recipeAct(page, () => stepForm.locator('button:has-text("Save")').click());
    await f.snap("43-step-saved", page);

    // move ingredient 0 down
    await page.click(`[data-edit-block="${BLOCK_ING_0}"]`);
    await page.waitForSelector(`#edit-${BLOCK_ING_0}:not([hidden])`);
    await recipeAct(page, () => page.locator(`#edit-${BLOCK_ING_0} button[formaction$="/move/down"]`).click());
    await f.snap("44-ingredient-moved-down", page);

    // add ingredient
    const ingDetails = page.locator("details.add-block").filter({ hasText: "Add ingredient" });
    await ingDetails.evaluate((el) => { el.open = true; });
    const ingAddForm = ingDetails.locator("form");
    await ingAddForm.locator('input[name="text"]').fill("flaky salt");
    await ingAddForm.locator('input[name="quantity"]').fill("1");
    await ingAddForm.locator('input[name="unit"]').fill("pinch");
    await ingAddForm.locator('input[name="optional"]').check();
    await recipeAct(page, () => ingAddForm.locator('button.primary').click());
    await f.snap("45-ingredient-added", page);

    // add step
    const stepDetails = page.locator("details.add-block").filter({ hasText: "Add step" });
    await stepDetails.evaluate((el) => { el.open = true; });
    const stepAddForm = stepDetails.locator("form");
    await stepAddForm.locator('textarea[name="text"]').fill("Serve hot.");
    await stepAddForm.locator('textarea[name="step_ingredients"]').fill("1 pinch flaky salt");
    await recipeAct(page, () => stepAddForm.locator('button.primary').click());
    await f.snap("46-step-added", page);

    // delete the added ingredient (last edit form containing flaky salt)
    const saltLink = page.locator('.ingredient-row', { hasText: "flaky salt" }).first();
    const saltId = await saltLink.getAttribute("data-edit-block");
    await saltLink.click();
    await page.waitForSelector(`#edit-${saltId}:not([hidden])`);
    await recipeAct(page, () => page.locator(`#edit-${saltId} button:has-text("Delete ingredient")`).click());
    await f.snap("47-ingredient-deleted", page);

    // edit recipe details
    await page.click("[data-action-menu] summary");
    await f.snap("48-recipe-action-menu-open", page);
    await page.click('[data-action-menu] a:has-text("Edit")');
    await page.waitForURL(/edit_meta=1/);
    await page.waitForTimeout(450);
    await f.snap("49-edit-meta-open", page);
    const details = page.locator("#recipe-details");
    await details.locator('input[name="title"]').fill("Stub Toast Deluxe Plus");
    await details.locator('input[name="plate_name"]').fill("Toast");
    await details.locator('textarea[name="description"]').fill("Toasted bread, salted butter, flaky salt.");
    await details.locator('input[name="servings"]').fill("4");
    await details.locator('input[name="prep_minutes"]').fill("3");
    await details.locator('input[name="cook_minutes"]').fill("5");
    await recipeAct(page, () => details.locator('button.primary').click());
    await f.snap("50-recipe-details-saved", page);

    // versions: open version 1, restore it
    const tabs = page.locator(".version-tabs a.version-tab");
    const tabCount = await tabs.count();
    await f.note("version-tab-count", tabCount);
    await page.goto(base + `/recipes/${ALICE_RECIPE}/versions/1`, { waitUntil: "load" });
    await waitLoaded(page);
    await f.snap("51-version-1-page", page);
    await recipeAct(page, () => page.click('form[action$="/restore"] button'));
    await f.snap("52-version-1-restored", page);
    // newest cannot be deleted: go to a page for a version where delete exists
    await page.goto(base + `/recipes/${ALICE_RECIPE}/versions/1`, { waitUntil: "load" });
    await waitLoaded(page);
    const delBtn = page.locator('form[action$="/delete"] button:has-text("Delete version")');
    const delCount = await delBtn.count();
    await f.note("old-version-delete-button", delCount);
    if (delCount > 0) {
      await recipeAct(page, () => delBtn.click());
      await f.snap("53-old-version-deleted", page);
    }

    // servings
    await f.goto(page, recipeUrl);
    await page.click(".serves-picker a.serves-choice:has-text('4')");
    await page.waitForFunction(() => !!document.querySelector(".serves-note"), null, { timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(200);
    await f.snap("54-serves-4", page);

    // chart
    await page.click('a.view-tab[data-recipe-view="chart"]');
    await page.waitForFunction(() => !!document.querySelector(".chart-detail, [data-chart-detail]"), null, { timeout: 8000 }).catch(() => {});
    await page.waitForTimeout(200);
    await f.snap("55-chart-view", page);
    // step 2 via chart link if present
    const step2 = page.locator('a[href*="step=2"]').first();
    if (await step2.count()) {
      await step2.click();
      await page.waitForTimeout(250);
      await f.snap("56-chart-step-2", page);
    }
    await page.keyboard.press("ArrowLeft");
    await page.waitForTimeout(250);
    await f.snap("57-chart-arrow-left", page);
    // timer value and chart cells
    const timerVal = await page.locator("[data-timer-value]").first().textContent().catch(() => "");
    await f.note("chart-timer-value", timerVal);
    await page.click('a.view-tab[data-recipe-view="standard"]');
    await page.waitForTimeout(250);

    // notes: add with photo
    await f.goto(page, recipeUrl);
    const noteDetails = page.locator("details.add-block").filter({ hasText: "Add note" });
    await noteDetails.evaluate((el) => { el.open = true; });
    const addNote = page.locator('form[action$="/notes"]').last();
    await addNote.locator('textarea[name="body"]').fill("Too salty with a whole stock cube. Use half next time.");
    await addNote.locator('input[name="photo"]').setInputFiles(SAMPLE_JPG);
    await fullPost(page, () => addNote.locator('button.primary').click(), "/notes", 20_000, 1200);
    await f.snap("58-note-with-photo-added", page);
    const notePhotoCount = await page.locator('.note-photo img').count();
    await f.note("note-photo-count", notePhotoCount);
    // edit newest note
    const noteItem = page.locator(".note", { hasText: "Too salty with a whole stock cube" }).first();
    await noteItem.locator("details.note-edit summary").click();
    await noteItem.locator('textarea[name="body"]').fill("A little less salt next time.");
    await recipeAct(page, () => noteItem.locator('button:has-text("Save note")').click());
    await f.snap("59-note-edited", page);
    // delete the edited note
    const noteItem2 = page.locator(".note", { hasText: "A little less salt next time." }).first();
    await noteItem2.locator("details.note-edit summary").click();
    await recipeAct(page, () => noteItem2.locator('button:has-text("Delete note")').click());
    await f.snap("60-note-deleted", page);

    // dish photo upload through the panel form (seed recipe already has photo)
    const upload = page.locator('form[action$="/thumbnail/upload"] input[type="file"]').first();
    if (await upload.count()) {
      const upWait = page.waitForResponse((r) => r.request().method() === "POST" && r.url().includes("/thumbnail/upload"), { timeout: 20_000 }).catch(() => null);
      await upload.setInputFiles(SAMPLE_JPG);
      await upWait;
      await page.waitForTimeout(1200);
      await page.waitForLoadState("load").catch(() => {});
      await f.snap("61-dish-photo-uploaded", page);
    }
    await page.close();
  });

  // ---------------------------------------------------------------- chat proposal
  await section("chat", async () => {
    const page = await f.page();
    const recipeUrl = `/recipes/${ALICE_RECIPE}`;
    await stubControl(side, "set", { chat: "proposal" });
    await f.goto(page, recipeUrl);
    // open chat if closed
    const disclosure = page.locator(".chat-disclosure");
    if ((await disclosure.getAttribute("open")) === null) {
      await page.locator("[data-chat-toggle]").click();
      await page.waitForTimeout(200);
    }
    await f.snap("70-chat-open", page);
    await page.fill("[data-chat-question]", "Please add flaky salt and rename it.");
    const askForm = page.locator('form[action$="/chat"]');
    await askForm.locator('button.primary').click();
    await page.waitForFunction(() => !!document.querySelector(".chat-bubble.is-pending, .chat-proposal"), null, { timeout: 8000 }).catch(() => {});
    await page.waitForSelector(".chat-proposal .chat-proposal-actions", { timeout: 25_000 }).catch(() => {});
    await page.waitForTimeout(300);
    await f.snap("71-chat-proposal", page);
    await page.screenshot({ path: path.join(results.dir, `chat-proposal-${side}.png`), fullPage: false }).catch(() => {});
    // Accept reloads the recipe page
    const acceptBtn = page.locator('.chat-proposal button:has-text("Accept")');
    if (await acceptBtn.count()) {
      await recipeAct(page, () => acceptBtn.click());
      await f.snap("72-chat-accepted", page);
      const titleAfter = await page.locator("h1").first().textContent().catch(() => "");
      await f.note("title-after-accept", titleAfter);
      // Undo button (make sure the chat drawer is open)
      const disc2 = page.locator(".chat-disclosure");
      if ((await disc2.getAttribute("open")) === null) {
        await page.locator("[data-chat-toggle]").click();
        await page.waitForTimeout(200);
      }
      const undo = page.locator('button:has-text("Undo")');
      if (await undo.count()) {
        await recipeAct(page, () => undo.first().click());
        await f.snap("73-chat-undo", page);
      }
    }
    // propose again then Deny
    if ((await page.locator(".chat-disclosure").getAttribute("open")) === null) {
      await page.locator("[data-chat-toggle]").click();
      await page.waitForTimeout(150);
    }
    await page.fill("[data-chat-question]", "Rename it again please.");
    await page.locator('form[action$="/chat"] button.primary').click();
    await page.waitForSelector('.chat-proposal button:has-text("Deny")', { timeout: 25_000 }).catch(() => {});
    await page.waitForTimeout(200);
    await f.snap("74-chat-proposal-second", page);
    const denyBtn = page.locator('.chat-proposal button:has-text("Deny")');
    if (await denyBtn.count()) {
      await postAct(page, () => denyBtn.click());
      await f.snap("75-chat-denied", page);
    }
    // Keep as note on the latest done answer
    if ((await page.locator(".chat-disclosure").getAttribute("open")) === null) {
      await page.locator("[data-chat-toggle]").click();
      await page.waitForTimeout(200);
    }
    const keep = page.locator('form.chat-keep button');
    if (await keep.count()) {
      await postAct(page, () => keep.last().click());
      await f.snap("76-chat-kept-as-note", page);
    }
    // Offered change: press the button, wait for it to save, then Undo it
    await stubControl(side, "set", { chat: "offer" });
    if ((await page.locator(".chat-disclosure").getAttribute("open")) === null) {
      await page.locator("[data-chat-toggle]").click();
      await page.waitForTimeout(200);
    }
    await page.fill("[data-chat-question]", "Could I add a pinch of salt?");
    await page.locator('form[action$="/chat"] button.primary').click();
    await page.waitForSelector(".chat-offer button.is-offer", { timeout: 25_000 });
    await page.waitForTimeout(200);
    await f.snap("76b-chat-offer", page, { offerButton: normalizeText(await page.locator(".chat-offer button.is-offer").innerText()) });
    const offerBtn = page.locator(".chat-offer button.is-offer");
    const offerWait = page.waitForResponse((r) => r.request().method() === "POST" && r.url().includes("/offer"), { timeout: 10_000 }).catch(() => null);
    await offerBtn.click();
    await offerWait;
    await page.waitForSelector('button:has-text("Undo")', { timeout: 30_000 });
    await page.waitForTimeout(400);
    await f.snap("76c-chat-offer-applied", page);
    const undoBtn = page.locator('button:has-text("Undo")').first();
    await recipeAct(page, () => undoBtn.click());
    await f.snap("76d-chat-offer-undone", page);
    await stubControl(side, "set", { chat: "plain" });
    // Clear chat
    const clear = page.locator('form[action$="/chat/clear"] button');
    if (await clear.count()) {
      await postAct(page, () => clear.click());
      await f.snap("77-chat-cleared", page);
    }
    // expand / collapse drawer
    const expand = page.locator("[data-chat-expand]");
    if (await expand.count() && await expand.isVisible().catch(() => false)) {
      await expand.click();
      await f.snap("78-chat-expanded", page);
      await page.click("[data-chat-expand]");
      await f.snap("79-chat-collapsed", page);
    }
    await stubControl(side, "set", { chat: "plain" });
    await page.close();
  });

  // ---------------------------------------------------------------- search/folders/sort
  await section("library", async () => {
    const page = await f.page();
    await f.goto(page, "/");
    await f.snap("80-home-az", page);
    // search as you type
    await page.locator("#search-q").type("toast", { delay: 60 });
    await page.waitForFunction(() => {
      const h = document.querySelector("#search-title h1");
      return h && h.textContent.includes("Results for");
    }, null, { timeout: 8000 });
    await page.waitForTimeout(200);
    await f.snap("81-search-results", page);
    // no matches
    await page.locator("#search-q").fill("zzzz");
    await page.waitForFunction(() => document.body.innerText.includes("No dishes match"), null, { timeout: 8000 });
    await f.snap("82-search-empty", page);
    await page.locator("#search-q").fill("");
    await page.waitForFunction(() => {
      const h = document.querySelector("#search-title h1");
      return h && h.textContent.trim() === "Recipes";
    }, null, { timeout: 8000 });
    await f.snap("83-search-cleared", page);

    // filing pin
    await f.goto(page, `/recipes/${ALICE_RECIPE}`);
    await page.locator("details.filing-disclosure summary").click();
    await page.selectOption('select[name="folder"]', "breakfast");
    await page.selectOption('select[name="cuisine"]', "other");
    await getAct(page, () => page.locator(".filing-form button").click(), (u) => /\/recipes\/[0-9a-f-]+/.test(new URL(u).pathname));
    await f.snap("84-filing-pinned", page);
    const filingText = await page.locator(".filing-disclosure summary").textContent().catch(() => "");
    await f.note("filing-summary", filingText.trim());

    // folders view
    await f.goto(page, "/");
    await page.click('form.view-toggle button[value="folders"]');
    await page.waitForFunction(() => document.querySelector('form.view-toggle button[value="folders"]')?.getAttribute("aria-pressed") === "true", null, { timeout: 8000 });
    await page.waitForTimeout(250);
    await f.snap("85-folders-view", page);
    // open folder breakfast
    const stack = page.locator('a.ticket-stack[href="/?folder=breakfast"]');
    if (await stack.count()) {
      await stack.first().click();
      await page.waitForFunction(() => !!document.querySelector("#search-results[data-open-folder]"), null, { timeout: 8000 }).catch(() => {});
      await page.waitForTimeout(250);
      await f.snap("86-folder-open", page);
      await page.click('a:has-text("All folders")');
      await page.waitForTimeout(250);
      await f.snap("87-folder-back", page);
    }
    // Sort now button if present
    const sortBtn = page.locator('form[action="/library/sort"] button');
    await f.note("sort-now-present", await sortBtn.count() > 0);
    if (await sortBtn.count()) {
      await sortBtn.click();
      await page.waitForTimeout(500);
      await f.snap("88-sorted-now", page);
    }
    // cuisines view
    await page.click('form.view-toggle button[value="cuisines"]');
    await page.waitForFunction(() => document.querySelector('form.view-toggle button[value="cuisines"]')?.getAttribute("aria-pressed") === "true", null, { timeout: 8000 }).catch(() => {});
    await page.waitForTimeout(250);
    await f.snap("89-cuisines-view", page);
    // back to az
    await page.click('form.view-toggle button[value="az"]');
    await page.waitForFunction(() => document.querySelector('form.view-toggle button[value="az"]')?.getAttribute("aria-pressed") === "true", null, { timeout: 8000 }).catch(() => {});
    await page.waitForTimeout(250);
    await f.snap("90-back-to-az", page);
    await page.close();
  });

  // ---------------------------------------------------------------- group/share/invite/copy
  await section("group", async () => {
    let page = await f.page();
    await f.goto(page, "/settings");
    await f.snap("100-settings-initial", page);
    // group section
    const group = page.locator("#settings-group");
    await f.note("group-members-initial", normalizeText(await group.locator(".group-members").innerText().catch(() => "")));
    // invite someone (no mail -> shown link)
    await group.locator("details.add-block summary").click().catch(() => {});
    await group.locator('input[name="email"]').fill("newperson@example.test");
    await Promise.all([
      page.waitForResponse((r) => r.url().includes("/settings/group/invite") && r.request().method() === "POST").catch(() => null),
      group.locator('form[action$="/settings/group/invite"] button.primary').click(),
    ]);
    await page.waitForSelector(".invite-link input", { timeout: 8000 });
    await f.snap("101-invite-link-shown", page);
    const inviteLink = await page.locator(".invite-link input").inputValue();
    await f.note("invite-link-shape", inviteLink.replace(/^https?:\/\/[^/]+/, "BASE").replace(/\/invites\/.+/, "/invites/<token>"));
    // reload: link is shown only once, pending invite listed
    await f.goto(page, "/settings");
    await f.snap("102-invite-link-reloaded", page);

    // invite link in a guest context: signup new account erin
    const guest = await f.ctx.browser().newContext({ viewport: { width: 1280, height: 900 } });
    const gp = await guest.newPage();
    await gp.goto(inviteLink, { waitUntil: "load" });
    await waitLoaded(gp);
    const gSnap = normalizeHtml(await gp.content());
    f.records["103-invite-link-guest"] = { url: normalizeHtml(gp.url().replace(SIDES[side].base, "")), title: await gp.title(), html: gSnap, text: normalizeText(await gp.locator("body").innerText()), extra: {} };
    await gp.fill("#username", "erin");
    await gp.fill("#password", "erin-pass-1234");
    await gp.fill("#confirm_password", "erin-pass-1234");
    const gpNav = gp.waitForEvent("framenavigated").catch(() => null);
    await gp.click('button[type="submit"]');
    await gpNav;
    await waitLoaded(gp);
    await gp.waitForTimeout(400);
    if (gp.url().includes("/onboarding")) {
      await getAct(gp, () => gp.click('form[action="/onboarding/skip"] button'), (u) => new URL(u).pathname === "/");
    }
    f.records["104-invite-signup-erin"] = { url: normalizeHtml(gp.url().replace(SIDES[side].base, "")), title: await gp.title(), html: normalizeHtml(await gp.content()), text: normalizeText(await gp.locator("body").innerText()), extra: {} };
    await gp.close();
    await guest.close();

    // Alice reloads settings: group has 3 members
    await f.goto(page, "/settings");
    await f.note("group-members-after-invite", normalizeText(await page.locator("#settings-group .group-members").innerText().catch(() => "")));
    await f.snap("105-settings-after-invite", page);
    // cancel the pending invite for newperson? Keep pending for later cancel test
    // share toggle on Alice's recipe
    await f.goto(page, `/recipes/${ALICE_RECIPE}`);
    await page.click("[data-action-menu] summary");
    const shareForm = page.locator('form[action$="/share"] button');
    await f.snap("106-share-state", page);
    if (await shareForm.count()) {
      const before = normalizeText(await shareForm.innerText());
      await recipeAct(page, () => shareForm.click());
      const after = normalizeText(await page.locator('form[action$="/share"] button').innerText());
      await f.note("share-toggle", { before, after });
      // toggle back to shared
      await page.click("[data-action-menu] summary");
      await recipeAct(page, () => page.locator('form[action$="/share"] button').click());
      await page.click("[data-action-menu] summary");
      await f.note("share-toggle-back", normalizeText(await page.locator('form[action$="/share"] button').innerText()));
      await f.snap("107-share-toggled-back", page);
    }

    // Bob sees shared recipe in Group view and copies it
    const bobCtx = await f.ctx.browser().newContext({ viewport: { width: 1280, height: 900 } });
    const bp = await bobCtx.newPage();
    await bp.goto(SIDES[side].base + "/login", { waitUntil: "load" });
    await bp.fill("#username", "bob");
    await bp.fill("#password", B.password);
    await bp.click('button[type="submit"]');
    await bp.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(bp);
    if (bp.url().includes("/onboarding")) {
      await getAct(bp, () => bp.click('form[action="/onboarding/skip"] button'), (u) => new URL(u).pathname === "/");
    }
    f.records["108-bob-home"] = { url: normalizeHtml(bp.url().replace(SIDES[side].base, "")), title: await bp.title(), html: normalizeHtml(await bp.content()), text: normalizeText(await bp.locator("body").innerText()), extra: {} };
    await bp.click('form.view-toggle button[value="group"]');
    await bp.waitForTimeout(450);
    f.records["109-bob-group-view"] = { url: normalizeHtml(bp.url().replace(SIDES[side].base, "")), title: await bp.title(), html: normalizeHtml(await bp.content()), text: normalizeText(await bp.locator("body").innerText()), extra: {} };
    await bp.goto(SIDES[side].base + `/recipes/${ALICE_RECIPE}`, { waitUntil: "load" });
    await waitLoaded(bp);
    f.records["110-bob-shared-recipe"] = { url: normalizeHtml(bp.url().replace(SIDES[side].base, "")), title: await bp.title(), html: normalizeHtml(await bp.content()), text: normalizeText(await bp.locator("body").innerText()), extra: {} };
    const oldBobUrl = bp.url();
    await bp.click('form[action$="/copy"] button');
    await bp.waitForFunction((old) => location.href !== old, oldBobUrl, { timeout: 8000 }).catch(() => {});
    await bp.waitForTimeout(500);
    f.records["111-bob-copied-recipe"] = { url: normalizeHtml(bp.url().replace(SIDES[side].base, "")), title: await bp.title(), html: normalizeHtml(await bp.content()), text: normalizeText(await bp.locator("body").innerText()), extra: {} };
    await bp.close();
    await bobCtx.close();
    await page.close();
  });

  // ---------------------------------------------------------------- settings forms
  await section("settings", async () => {
    const page = await f.page();
    await f.goto(page, "/settings");
    // AI provider: select existing endpoint, change model/effort, submit
    const providerForm = page.locator("form[data-provider-form]");
    const endpointRadio = providerForm.locator(`input[name="provider"][value="${ALICE_ENDPOINT}"]`);
    await endpointRadio.check().catch(() => {});
    await page.waitForTimeout(200);
    const modelInput = providerForm.locator(`#endpoint-model-${ALICE_ENDPOINT}`);
    await modelInput.fill("stub-model-2");
    const effort = providerForm.locator('input[name="reasoning_effort"][value="high"]');
    if (await effort.count()) await effort.check().catch(() => {});
    await f.snap("120-settings-ai-edited", page);
    await settingsAct(page, () => providerForm.evaluate((form) => form.requestSubmit()));
    await page.waitForTimeout(2400);
    await f.snap("121-settings-ai-saved", page);
    const savedProvider = await page.locator('form[data-provider-form] input[name="provider"]:checked').getAttribute("value").catch(() => "");
    const savedModel = await page.locator(`#endpoint-model-${ALICE_ENDPOINT}`).inputValue().catch(() => "");
    await f.note("ai-saved", { savedProvider, savedModel, effort: await page.locator('input[name="reasoning_effort"]:checked').getAttribute("value").catch(() => "") });

    // Test key
    const testBtn = page.locator(`button[form="check-endpoint-${ALICE_ENDPOINT}"]`);
    if (await testBtn.count()) {
      await settingsAct(page, () => testBtn.click({ force: true }));
      await f.snap("122-endpoint-checked", page);
    }
    // Add provider through settings add form
    const addDetails = page.locator("#add-provider-block");
    await addDetails.evaluate((el) => { el.open = true; });
    const addForm = addDetails.locator("form");
    const presetSel = addForm.locator('select[name="provider"]');
    const options = await presetSel.locator("option").evaluateAll((els) => els.map((e) => ({ value: e.value, custom: e.getAttribute("data-custom") })));
    const custom = options.find((o) => o.custom === "true" || o.custom === "1") || options.find((o) => o.value.includes("custom")) || options[options.length - 1];
    await presetSel.selectOption(custom.value);
    await addForm.locator('input[name="base_url"]').fill("http://stubs:8081/v1");
    await addForm.locator('input[name="model"]').fill("stub-model");
    await addForm.locator('input[name="api_key"]').fill("new-test-key");
    await f.snap("123-settings-add-provider-filled", page);
    await settingsAct(page, () => addForm.locator('button.primary').click());
    await f.snap("124-settings-provider-added", page);
    const endpointCount = await page.locator('form[data-provider-form] .ai-tile input[name="provider"]').count();
    await f.note("provider-tile-count", endpointCount);
    await page.waitForTimeout(1200);
    // Remove the newly added endpoint (not ALICE_ENDPOINT, not subscription)
    const removeBtns = page.locator('button[form^="remove-endpoint-"]');
    const rcount = await removeBtns.count();
    if (rcount > 1) {
      const target = removeBtns.last();
      await settingsAct(page, () => target.click({ force: true }));
      await f.snap("125-settings-provider-removed", page);
    }

    // cleaner form: keep same as AI provider (blank) save, then endpoint
    const cleaner = page.locator("#settings-cleaner");
    await settingsAct(page, () => cleaner.locator('form[action$="/settings/media-cleaner"]').evaluate((f) => f.requestSubmit()));
    await f.snap("126-settings-cleaner-saved", page);

    // web search add / delete
    const wsDetails = page.locator("details.add-block").filter({ has: page.locator('form[action="/settings/web-search"]') });
    await wsDetails.evaluate((el) => { el.open = true; });
    const wsForm = page.locator('form[action="/settings/web-search"]');
    await wsForm.locator('select[name="provider"]').selectOption({ index: 0 }).catch(() => {});
    await wsForm.locator('input[name="api_key"]').fill("stub-search-key");
    await settingsAct(page, () => wsForm.locator('button.primary').click());
    await f.snap("127-settings-web-search-added", page);
    const delWs = page.locator('form[action="/settings/web-search/delete"] button');
    if (await delWs.count()) {
      await settingsAct(page, () => delWs.click());
      await f.snap("128-settings-web-search-deleted", page);
    }

    // units
    await page.locator('form[action="/settings/measurements"] input[value="imperial"]').check();
    await settingsAct(page, () => page.locator('form[action="/settings/measurements"] button.primary').click());
    await f.snap("129-settings-units-imperial", page);

    // step moments off/on
    const momentsForm = page.locator('form[action="/settings/step-moments"]');
    if (await momentsForm.locator('input[name="enabled"]').isChecked()) await momentsForm.locator('input[name="enabled"]').uncheck();
    await settingsAct(page, () => momentsForm.locator('button.primary').click());
    await f.snap("130-settings-moments-off", page);
    await page.locator('form[action="/settings/step-moments"] input[name="enabled"]').check();
    await settingsAct(page, () => page.locator('form[action="/settings/step-moments"] button.primary').click());
    await f.snap("131-settings-moments-on", page);

    // recipe chat off/on
    const chatForm = page.locator('form[action="/settings/recipe-chat"]');
    if (await chatForm.locator('input[name="enabled"]').isChecked()) await chatForm.locator('input[name="enabled"]').uncheck();
    await settingsAct(page, () => chatForm.locator('button.primary').click());
    await f.snap("132-settings-chat-off", page);
    await page.locator('form[action="/settings/recipe-chat"] input[name="enabled"]').check();
    await settingsAct(page, () => page.locator('form[action="/settings/recipe-chat"] button.primary').click());
    await f.snap("133-settings-chat-on", page);

    // developer tools search engine
    const dev = page.locator("details.developer-tools");
    await dev.evaluate((el) => { el.open = true; });
    const searchForm = dev.locator('form[action="/settings/search-engine"]');
    await searchForm.locator('input[value="bm25"]').check();
    await settingsAct(page, () => searchForm.locator('button.primary').click());
    await f.snap("134-settings-search-bm25", page);
    // restore embeddings
    const searchForm2 = page.locator('details.developer-tools form[action="/settings/search-engine"]');
    await searchForm2.locator('input[value="embeddings"]').check();
    await settingsAct(page, () => searchForm2.locator('button.primary').click());

    // group: grants save, cancel pending invite, leave? (leave tested with erin)
    const grants = page.locator('form[action="/settings/group/ai-grants"]');
    if (await grants.count()) {
      const boxes = grants.locator('input[name="grantee"]');
      const n = await boxes.count();
      if (n > 0) {
        const first = boxes.first();
        if (await first.isChecked()) await first.uncheck(); else await first.check();
        await settingsAct(page, () => grants.locator('button.primary').click());
        await f.snap("135-settings-ai-grants-toggled", page);
        // toggle back
        const grants2 = page.locator('form[action="/settings/group/ai-grants"]');
        if (await grants2.locator('input[name="grantee"]').count() > 0) {
          const b0 = grants2.locator('input[name="grantee"]').first();
          if (await b0.isChecked()) await b0.uncheck(); else await b0.check();
          await settingsAct(page, () => grants2.locator('button.primary').click());
          await f.snap("136-settings-ai-grants-restored", page);
        }
      }
    }
    const cancelInvite = page.locator('#settings-group form[action$="/cancel"] button');
    const invCount = await cancelInvite.count();
    if (invCount > 0) {
      await settingsAct(page, () => cancelInvite.first().click());
      await f.snap("137-settings-invite-cancelled", page);
    }

    // devices: link a device -> QR + code; pair by API; remove one device
    const pairWait = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith("/settings/devices/pair") && r.status() === 200, { timeout: 10_000 }).catch(() => null);
    await page.locator('form[action="/settings/devices/pair"] button').click();
    await pairWait;
    await page.waitForSelector(".pairing-panel .pairing-code code", { timeout: 8000 });
    const code = (await page.locator(".pairing-code code").textContent()).trim();
    const qrSvg = await page.locator("svg.pairing-qr").evaluate((el) => ({ pathLength: el.querySelector("path")?.getAttribute("d")?.length || 0, title: el.querySelector("title")?.textContent || "" }));
    await f.snap("138-devices-pairing", page);
    await f.note("pairing", { codeLength: code.length, codeIsDigits: /^[0-9]{4}$/.test(code), qrPathLengthBucket: qrSvg.pathLength > 100, qrTitleShape: qrSvg.title.replace(/#[0-9]{4}$/, "#<code>").replace(/:\/\/[^/]+/, "://<host>") });
    // pair through /v1/pair
    const pairRes = await page.context().request.post(base + "/v1/pair", { data: { code, deviceName: "Browser Phone" }, headers: { origin: base } });
    await f.note("pair-api-status", pairRes.status());
    await f.goto(page, "/settings");
    await f.snap("139-devices-after-pair", page);
    const removeBrowser = page.locator('form[action^="/settings/devices/"] button[aria-label="Remove Browser Phone"]');
    if (await removeBrowser.count()) {
      await settingsAct(page, () => removeBrowser.click({ force: true }));
      await f.snap("140-device-removed", page);
    }

    // display settings
    await f.goto(page, "/settings/display");
    await f.snap("141-display-page", page);
    await page.locator('input[name="mode"][value="eink"]').check();
    await fullPost(page, () => page.click('form[action="/settings/display"] button.primary'), "/settings/display", 10_000, 900);
    await f.snap("142-display-saved", page);
    const displayCookie = (await f.ctx.cookies()).find((c) => c.name === "recipe_display")?.value || "";
    await f.note("display-cookie", displayCookie);
    // reload: notice gone
    await f.goto(page, "/settings/display");
    await f.snap("143-display-reloaded", page);
    await page.locator('input[name="mode"][value="colour"]').check();
    await fullPost(page, () => page.click('form[action="/settings/display"] button.primary'), "/settings/display", 10_000, 900);

    // media debugger UI run (boosted form -> 303 -> run page)
    await f.goto(page, "/settings/media-debug");
    await page.fill("#debug-urls", REEL);
    const dbgWait = page.waitForResponse((r) => r.request().method() === "GET" && /\/settings\/media-debug\/[0-9a-f-]+/.test(new URL(r.url()).pathname) && r.status() === 200, { timeout: 10_000 }).catch(() => null);
    await page.click('button:has-text("Run extraction")');
    await dbgWait;
    await page.waitForFunction(() => document.body.innerText.includes("All URLs finished."), null, { timeout: 30_000 });
    await f.snap("144-media-debug-finished", page);

    // account password page wrong then right (boosted forms)
    await f.goto(page, "/settings/password");
    await page.fill("#current_password", "not-the-password");
    await page.fill("#new_password", "new-alice-pass-1234");
    await page.fill("#confirm_password", "new-alice-pass-1234");
    const wrongPw = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith("/settings/password"), { timeout: 10_000 }).catch(() => null);
    await page.click('form[action="/settings/password"] button[type="submit"]');
    await wrongPw;
    await page.waitForTimeout(700);
    await f.snap("145-password-wrong-current", page);
    await page.fill("#current_password", A.password);
    await page.fill("#new_password", "new-alice-pass-1234");
    await page.fill("#confirm_password", "new-alice-pass-1234");
    await getAct(page, () => page.click('form[action="/settings/password"] button[type="submit"]'), (u) => new URL(u).pathname === "/settings");
    await f.snap("146-password-changed", page);
    // change back
    await f.goto(page, "/settings/password");
    await page.fill("#current_password", "new-alice-pass-1234");
    await page.fill("#new_password", A.password);
    await page.fill("#confirm_password", A.password);
    await getAct(page, () => page.click('form[action="/settings/password"] button[type="submit"]'), (u) => new URL(u).pathname === "/settings");
    await f.snap("147-password-restored", page);

    await page.close();
  });

  // ---------------------------------------------------------------- export / import / deletion / logout all
  await section("transfer-account", async () => {
    const page = await f.page();
    await f.goto(page, "/settings/library-data");
    await f.snap("150-library-data", page);
    const [download] = await Promise.all([
      page.waitForEvent("download"),
      page.click('a[href="/settings/library-data/export"]'),
    ]);
    const exportPath = path.join(results.dir, `export-all-${side}.json`);
    await download.saveAs(exportPath);
    const exported = JSON.parse(fs.readFileSync(exportPath, "utf8"));
    f.records["151-export-all-json"] = { extra: { normalized: normalizeExported(exported), bytes: fs.statSync(exportPath).size > 0 } };
    // single recipe export
    await f.goto(page, `/recipes/${ALICE_RECIPE}`);
    const [dl2] = await Promise.all([
      page.waitForEvent("download"),
      page.click('[data-action-menu] summary').then(() => page.click('[data-action-menu] a:has-text("Export")')),
    ]);
    const singlePath = path.join(results.dir, `export-one-${side}.json`);
    await dl2.saveAs(singlePath);
    const single = JSON.parse(fs.readFileSync(singlePath, "utf8"));
    f.records["152-export-one-json"] = { extra: { normalized: normalizeExported(single) } };

    // import the exported all JSON into the same library
    await f.goto(page, "/settings/library-data");
    const beforeCount = await page.locator("#library-data-export .block-note").innerText().catch(() => "");
    await page.setInputFiles('form[action="/settings/library-data"] input[type="file"]', exportPath);
    await fullPost(page, () => page.click('form[action="/settings/library-data"] button.primary'), "/settings/library-data", 20_000, 1200);
    await f.snap("153-library-data-imported", page);
    const afterCount = await page.locator("#library-data-export .block-note").innerText().catch(() => "");
    await f.note("import-counts", { beforeCount: normalizeText(beforeCount), afterCount: normalizeText(afterCount) });

    // import bad JSON shows errors
    const badPath = path.join(results.dir, "bad-import.json");
    fs.writeFileSync(badPath, "{not valid json");
    await f.goto(page, "/settings/library-data");
    await page.setInputFiles('form[action="/settings/library-data"] input[type="file"]', badPath);
    await fullPost(page, () => page.click('form[action="/settings/library-data"] button.primary'), "/settings/library-data", 20_000, 1000);
    await f.snap("154-library-data-bad-import", page);

    // account deletion: use Dave in a separate context (created in auth flow)
    const daveCtx = await f.ctx.browser().newContext({ viewport: { width: 1280, height: 900 } });
    const dp = await daveCtx.newPage();
    daveCtx.on("page", () => {});
    const dlg = [];
    dp.on("dialog", async (d) => { dlg.push(d.message()); await d.accept(); });
    await dp.goto(SIDES[side].base + "/login", { waitUntil: "load" });
    await dp.fill("#username", "dave");
    await dp.fill("#password", "dave-pass-1234");
    await dp.click('button[type="submit"]');
    await dp.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(dp);
    if (dp.url().includes("/onboarding")) {
      await getAct(dp, () => dp.click('form[action="/onboarding/skip"] button'), (u) => new URL(u).pathname === "/");
    }
    await dp.goto(SIDES[side].base + "/settings/delete-account", { waitUntil: "load" });
    await waitLoaded(dp);
    f.records["155-delete-account-page"] = { url: normalizeHtml(dp.url().replace(SIDES[side].base, "")), title: await dp.title(), html: normalizeHtml(await dp.content()), text: normalizeText(await dp.locator("body").innerText()), extra: {} };
    const delWait = dp.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith("/settings/delete-account"), { timeout: 12_000 }).catch(() => null);
    await dp.click('form[action="/settings/delete-account"] button.danger');
    await delWait;
    await dp.waitForTimeout(1200);
    await waitLoaded(dp);
    f.records["156-after-delete-account"] = { url: normalizeHtml(dp.url().replace(SIDES[side].base, "")), title: await dp.title(), html: normalizeHtml(await dp.content()), text: normalizeText(await dp.locator("body").innerText()), extra: { dialogs: dlg.map((x) => x.replace(/dave/g, "<user>")) } };
    await dp.close();
    await daveCtx.close();

    // logout all with two accounts in one browser context
    const multi = await f.ctx.browser().newContext({ viewport: { width: 1280, height: 900 } });
    const mp = await multi.newPage();
    await mp.goto(SIDES[side].base + "/login", { waitUntil: "load" });
    await mp.fill("#username", "alice");
    await mp.fill("#password", A.password);
    await mp.click('button[type="submit"]');
    await mp.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(mp);
    await mp.click("[data-account-menu] summary");
    await Promise.all([mp.waitForURL("**/login"), mp.click('a:has-text("Sign in to another account")')]);
    await waitLoaded(mp);
    await mp.fill("#username", "bob");
    await mp.fill("#password", B.password);
    await mp.click('button[type="submit"]');
    await mp.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 }).catch(() => {});
    await waitLoaded(mp);
    if (mp.url().includes("/onboarding")) {
      await getAct(mp, () => mp.click('form[action="/onboarding/skip"] button'), (u) => new URL(u).pathname === "/");
    }
    await mp.click("[data-account-menu] summary");
    const logoutAll = mp.locator('form[action="/logout/all"] button');
    await f.note("logout-all-present", await logoutAll.count());
    if (await logoutAll.count()) {
      await fullPost(mp, () => logoutAll.click(), "/logout/all", 10_000, 1000);
      f.records["157-logout-all"] = { url: normalizeHtml(mp.url().replace(SIDES[side].base, "")), title: await mp.title(), html: normalizeHtml(await mp.content()), text: normalizeText(await mp.locator("body").innerText()), extra: {} };
      const mod = await mp.goto(SIDES[side].base + "/settings", { waitUntil: "load" });
      await waitLoaded(mp);
      f.records["158-after-logout-all-protected"] = { url: normalizeHtml(mp.url().replace(SIDES[side].base, "")), title: await mp.title(), html: normalizeHtml(await mp.content()), text: normalizeText(await mp.locator("body").innerText()), extra: { status: mod?.status() } };
    }
    await mp.close();
    await multi.close();
    await page.close();
  });

  await context.close();
  return { records: f.records, dialogs: f.dialogs, logs: f.logs };
}

function normalizeExported(value) {
  const text = normalizeHtml(JSON.stringify(value));
  const obj = JSON.parse(text);
  if (Array.isArray(obj.recipes)) {
    obj.recipes = obj.recipes
      .map((r) => ({ ...r }))
      .sort((a, b) => JSON.stringify(a).localeCompare(JSON.stringify(b)));
  }
  return obj;
}

function compareRecord(results, key, rust, blood) {
  if (!rust && !blood) return;
  if (!rust || !blood) {
    results.add({ name: `behaviour:${key}`, equal: false, detail: `only ${rust ? "rust" : "blood"} recorded`, page: key });
    return;
  }
  if (rust.error || blood.error) {
    results.add({ name: `behaviour:${key}`, equal: !(rust.error && blood.error) && JSON.stringify(rust) === JSON.stringify(blood), detail: `rust=${rust.error || "ok"} blood=${blood.error || "ok"}`, page: key });
    return;
  }
  const fields = ["url", "title", "html", "text"];
  const diffs = [];
  for (const f of fields) {
    if ((rust[f] ?? "") !== (blood[f] ?? "")) {
      const d = firstDiff(rust[f] ?? "", blood[f] ?? "");
      diffs.push(`${f} differs at ${d?.at} (${(rust[f] ?? "").length} vs ${(blood[f] ?? "").length}): rust="…${d?.a}…" blood="…${d?.b}…"`);
    }
  }
  if (JSON.stringify(rust.extra ?? {}) !== JSON.stringify(blood.extra ?? {})) {
    const d = firstDiff(JSON.stringify(rust.extra ?? {}), JSON.stringify(blood.extra ?? {}));
    diffs.push(`extra differs: rust=${JSON.stringify(rust.extra)} blood=${JSON.stringify(blood.extra)}`);
  }
  if (diffs.length) {
    const dir = path.join(results.dir, "diffs");
    fs.mkdirSync(dir, { recursive: true });
    if (rust.html) fs.writeFileSync(path.join(dir, `${sanitize(key)}__rust.html`), rust.html);
    if (blood.html) fs.writeFileSync(path.join(dir, `${sanitize(key)}__blood.html`), blood.html);
  }
  results.add({
    name: `behaviour:${key}`, equal: diffs.length === 0, page: key,
    detail: diffs.join(" | "),
    files: diffs.length ? {
      rust: rust.html ? path.relative(OUT, path.join(results.dir, "diffs", `${sanitize(key)}__rust.html`)) : undefined,
      blood: blood.html ? path.relative(OUT, path.join(results.dir, "diffs", `${sanitize(key)}__blood.html`)) : undefined,
    } : undefined,
  });
}

async function main() {
  const results = new Results("behaviour");
  const browser = await launchBrowser("chromium");
  const sides = {};
  sides.rust = await runSide("rust", browser, results);
  fs.writeFileSync(path.join(results.dir, "rust-records.json"), JSON.stringify(sides.rust, null, 2));
  sides.blood = await runSide("blood", browser, results);
  fs.writeFileSync(path.join(results.dir, "blood-records.json"), JSON.stringify(sides.blood, null, 2));
  const keys = new Set([...Object.keys(sides.rust.records), ...Object.keys(sides.blood.records)]);
  for (const key of [...keys].sort()) compareRecord(results, key, sides.rust.records[key], sides.blood.records[key]);
  const cleanLogs = (l) => ({ console: l.console, pageerror: l.pageerror, bad: l.bad, failed: l.failed.filter((x) => !x.includes("net::ERR_ABORTED")) });
  results.add({
    name: "behaviour:console-errors", equal: JSON.stringify(cleanLogs(sides.rust.logs)) === JSON.stringify(cleanLogs(sides.blood.logs)),
    detail: `rust=${JSON.stringify(cleanLogs(sides.rust.logs))} blood=${JSON.stringify(cleanLogs(sides.blood.logs))}`,
  });
  results.add({
    name: "behaviour:dialogs", equal: JSON.stringify(sides.rust.dialogs) === JSON.stringify(sides.blood.dialogs),
    detail: `rust=${JSON.stringify(sides.rust.dialogs)} blood=${JSON.stringify(sides.blood.dialogs)}`,
  });
  await browser.close();
  results.finish({ keys: keys.size });
}

main().catch((e) => { console.error(e); process.exit(1); });
