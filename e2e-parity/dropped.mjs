// Dropped features check: mail recovery, cloud sync and ChatGPT/Claude
// subscription sign-in must not be offered or linked on any Blood page.
// Also compares dropped route statuses with the Rust original and collects
// rendered text for reviewing awkward wording.
import fs from "node:fs";
import path from "node:path";
import {
  OUT, SIDES, A, B, C, ALICE_RECIPE, BOB_RECIPE, ALICE_DRAFT, ALICE_ENDPOINT, BLOCK_ING_0, BLOCK_STEP_0,
  INVITE_CAROL, Results, normalizeHtml, normalizeText, htmlToText, apiLogin, cookieHeader, prepareSideState, waitFor, sleep,
} from "./common.mjs";

const MAIL = [
  [/\/forgot\b/gi, "/forgot route"],
  [/Forgot password/gi, "Forgot password"],
  [/\/settings\/email\b/gi, "/settings/email route"],
  [/Recovery email/gi, "Recovery email"],
  [/password recovery/gi, "password recovery"],
];
const CLOUD = [
  [/\/settings\/cloud\b/gi, "/settings/cloud route"],
  [/Cloud sync/gi, "Cloud sync"],
  [/cloud sync/gi, "cloud sync"],
  [/Sync passphrase/gi, "Sync passphrase"],
  [/rrkey:/gi, "rrkey key"],
  [/Create cloud sync/gi, "Create cloud sync"],
];
const SUBSCRIPTION = [
  [/\/settings\/authorise-(codex|claude)/gi, "authorise route"],
  [/\/settings\/check\/(codex|claude)/gi, "check subscription route"],
  [/\/settings\/disconnect\/(codex|claude)/gi, "disconnect subscription route"],
  [/ChatGPT/gi, "ChatGPT"],
  [/\bClaude\b/gi, "Claude"],
  [/Codex/gi, "Codex"],
  [/subscription/gi, "subscription"],
  [/Pro\s*\/\s*Max/gi, "Pro / Max"],
  [/Plus\/Pro/gi, "Plus/Pro"],
  [/Connect ChatGPT/gi, "Connect ChatGPT"],
  [/Connect Claude/gi, "Connect Claude"],
];

const DROPPED_ROUTES = [
  ["GET", "/settings/authorise-codex"],
  ["GET", "/settings/authorise-codex/status/x"],
  ["POST", "/settings/authorise-codex/check/x"],
  ["GET", "/settings/authorise-claude"],
  ["POST", "/settings/authorise-claude"],
  ["POST", "/settings/check/codex"],
  ["POST", "/settings/check/claude"],
  ["POST", "/settings/disconnect/codex"],
  ["POST", "/settings/disconnect/claude"],
  ["POST", "/settings/cloud/start"],
  ["POST", "/settings/cloud/verify"],
  ["POST", "/settings/cloud/cancel"],
  ["POST", "/settings/cloud/unlock"],
  ["POST", "/settings/cloud/key"],
  ["POST", "/settings/cloud/new-key"],
  ["GET", "/settings/cloud/show-key"],
  ["POST", "/settings/cloud/sync"],
  ["POST", "/settings/cloud/unlink"],
  ["POST", "/settings/cloud/passphrase"],
  ["GET", "/settings/cloud/delete"],
  ["POST", "/settings/cloud/delete"],
];

async function fetchPage(base, cookie, pathname) {
  const res = await fetch(base + pathname, { headers: cookie ? { cookie } : {}, redirect: "manual" });
  const body = await res.text();
  return { status: res.status, location: res.headers.get("location") || "", body };
}

function scan(text, patterns) {
  const hits = [];
  for (const [re, label] of patterns) {
    re.lastIndex = 0;
    let m;
    while ((m = re.exec(text))) {
      const start = Math.max(0, m.index - 70);
      const end = Math.min(text.length, m.index + m[0].length + 90);
      hits.push({ label, match: m[0], snippet: text.slice(start, end).replace(/\s+/g, " ") });
      if (hits.length > 40) break;
    }
  }
  return hits;
}

async function main() {
  const results = new Results("dropped");
  const blood = SIDES.blood.base;
  const rust = SIDES.rust.base;
  const st = await prepareSideState("blood");
  const aliceState = await apiLogin("blood", A.username, A.password);
  const bobState = await apiLogin("blood", B.username, B.password);
  const carolState = await apiLogin("blood", C.username, C.password);
  const aliceCookie = cookieHeader(aliceState);
  const bobCookie = cookieHeader(bobState);
  const carolCookie = cookieHeader(carolState);
  const guestCookie = "";

  const pages = [
    ["login", "/login", guestCookie],
    ["forgot-404", "/forgot", guestCookie],
    ["reset-expired", "/reset/not-a-token", guestCookie],
    ["verify-expired", "/email/verify/not-a-token", guestCookie],
    ["invite", `/invites/${INVITE_CAROL}`, guestCookie],
    ["error-404", "/nope", guestCookie],
    ["home", "/", aliceCookie],
    ["home-search", "/?q=toast", aliceCookie],
    ["home-folder", "/?folder=breakfast", aliceCookie],
    ["add-recipe", "/recipes/new", aliceCookie],
    ["recipe", `/recipes/${ALICE_RECIPE}`, aliceCookie],
    ["recipe-chart", `/recipes/${ALICE_RECIPE}?view=chart`, aliceCookie],
    ["recipe-version", `/recipes/${ALICE_RECIPE}/versions/1`, aliceCookie],
    ["recipe-delete", `/recipes/${ALICE_RECIPE}/delete`, aliceCookie],
    ["recipe-chat", `/recipes/${ALICE_RECIPE}/chat`, aliceCookie],
    ["draft", `/ai/drafts/${ALICE_DRAFT}`, aliceCookie],
    ["draft-thumbs", `/ai/drafts/${st.importDraft}`, aliceCookie],
    ["import-done", `/ai/import/${st.importRun}`, aliceCookie],
    ["import-failed", `/ai/import/${st.failedRun}`, aliceCookie],
    ["settings-alice", "/settings", aliceCookie],
    ["settings-carol", "/settings", carolCookie],
    ["password", "/settings/password", aliceCookie],
    ["delete-account", "/settings/delete-account", aliceCookie],
    ["display", "/settings/display", aliceCookie],
    ["library-data", "/settings/library-data", aliceCookie],
    ["media-debug", "/settings/media-debug", aliceCookie],
    ["media-debug-run", `/settings/media-debug/${st.debugRun}`, aliceCookie],
    ["onboarding", "/onboarding", aliceCookie],
    ["onboarding-carol", "/onboarding", carolCookie],
    ["onboarding-key", "/onboarding/api-key", aliceCookie],
    ["accounts-new", "/accounts/new", aliceCookie],
    ["settings-email-404", "/settings/email", aliceCookie],
    ["bob-home", "/", bobCookie],
    ["bob-recipe", `/recipes/${BOB_RECIPE}`, bobCookie],
    ["bob-settings", "/settings", bobCookie],
    ["shared-recipe", `/recipes/${ALICE_RECIPE}`, bobCookie],
  ];

  const texts = {};
  const findings = { mail: [], cloud: [], subscription: [] };
  for (const [name, url, cookie] of pages) {
    const page = await fetchPage(blood, cookie, url);
    const html = page.body;
    const text = htmlToText(html);
    texts[name] = { status: page.status, location: page.location, text, htmlLength: html.length };
    // Mail/cloud: href/actions and visible text both matter. Subscription:
    // inspect visible text and real links/actions, not legacy CSS class names
    // such as codex-status.
    findings.mail.push(...scan(html, MAIL).map((h) => ({ page: name, ...h })));
    findings.cloud.push(...scan(html, CLOUD).map((h) => ({ page: name, ...h })));
    const subText = [
      [/ChatGPT/gi, "ChatGPT"], [/\bClaude\b/gi, "Claude"], [/subscription/gi, "subscription"],
      [/Pro\s*\/\s*Max/gi, "Pro / Max"], [/Plus\/Pro/gi, "Plus/Pro"],
    ];
    findings.subscription.push(...scan(text, subText).map((h) => ({ page: name, ...h })));
  }
  fs.writeFileSync(path.join(results.dir, "blood-pages-text.json"), JSON.stringify(texts, null, 2));

  const bloodHits = { mail: findings.mail, cloud: findings.cloud, subscription: findings.subscription };
  for (const kind of ["mail", "cloud", "subscription"]) {
    results.add({
      name: `dropped:blood-${kind}-refs`, equal: bloodHits[kind].length === 0,
      detail: bloodHits[kind].length === 0 ? "none" : JSON.stringify(bloodHits[kind].slice(0, 15)),
    });
  }

  // Check links/forms explicitly point at dropped routes anywhere in rendered Blood HTML.
  const droppedHref = /\/(?:forgot|settings\/email|settings\/cloud|settings\/authorise|settings\/check|settings\/disconnect)/;
  const badLinks = [];
  for (const [name, url, cookie] of pages) {
    const res = await fetchPage(blood, cookie, url);
    const matches = [...res.body.matchAll(/(?:href|action|hx-get|hx-post)="([^"]+)"/g)].map((m) => m[1]).filter((u) => droppedHref.test(u));
    if (matches.length) badLinks.push({ page: name, links: [...new Set(matches)] });
  }
  results.add({ name: "dropped:blood-links", equal: badLinks.length === 0, detail: JSON.stringify(badLinks) });

  // Route status comparison for all dropped routes.
  const aliceRust = cookieHeader(await apiLogin("rust", A.username, A.password));
  const aliceBlood = aliceCookie;
  const routeRows = [];
  for (const [method, route] of DROPPED_ROUTES) {
    const call = async (base, cookie) => {
      const res = await fetch(base + route, {
        method,
        headers: { cookie, origin: base, "sec-fetch-site": "same-origin", "content-type": "application/x-www-form-urlencoded" },
        body: method === "POST" ? "" : undefined,
        redirect: "manual",
      });
      return { status: res.status, location: res.headers.get("location") || "" };
    };
    const rb = await call(blood, aliceBlood);
    const rr = await call(rust, aliceRust);
    routeRows.push({ method, route, blood: rb, rust: rr });
    if (rb.status !== 404) results.add({ name: `dropped:route:${method} ${route}`, equal: false, detail: `Blood answered ${rb.status} ${rb.location}, expected 404 (Rust ${rr.status})` });
  }
  for (const route of ["/forgot", "/settings/email"]) {
    const bGet = await fetch(blood + route, { headers: { cookie: aliceBlood }, redirect: "manual" });
    const bPost = await fetch(blood + route, { method: "POST", headers: { cookie: aliceBlood, "content-type": "application/x-www-form-urlencoded", origin: blood, "sec-fetch-site": "same-origin" }, body: "account=alice", redirect: "manual" });
    routeRows.push({ method: "GET", route, blood: { status: bGet.status }, rust: null });
    routeRows.push({ method: "POST", route, blood: { status: bPost.status }, rust: null });
    if (bGet.status !== 404 || bPost.status !== 404) results.add({ name: `dropped:no-mail-route:${route}`, equal: false, detail: `GET ${bGet.status} POST ${bPost.status}` });
  }
  results.add({ name: "dropped:route-statuses", equal: true, detail: "listed in results", rows: routeRows });

  // Original feature existence proof (with CLOUD_SYNC_URL set by the harness):
  const rustSettings = await fetchPage(rust, aliceRust, "/settings");
  const rustOnboarding = await fetchPage(rust, aliceRust, "/onboarding");
  const rustLogin = await fetchPage(rust, "", "/login");
  const proves = {
    rustSettingsHasCloud: /Cloud sync/.test(rustSettings.body),
    rustSettingsHasSubscriptions: /ChatGPT|Claude/.test(rustSettings.body),
    rustOnboardingHasSubscriptions: /ChatGPT|Claude/.test(rustOnboarding.body),
    rustLoginHasForgot: /Forgot password|\/forgot/.test(rustLogin.body),
    bloodSettingsHasCloud: /Cloud sync/.test((await fetchPage(blood, aliceBlood, "/settings")).body),
    bloodSettingsHasSubscriptions: /ChatGPT|Claude/.test((await fetchPage(blood, aliceBlood, "/settings")).body),
    bloodOnboardingHasSubscriptions: /ChatGPT|Claude/.test((await fetchPage(blood, aliceBlood, "/onboarding")).body),
    bloodLoginHasForgot: /Forgot password|\/forgot/.test((await fetchPage(blood, "", "/login")).body),
    bloodCarolSettingsNotice: /ChatGPT and Claude subscription sign-in is not available here/.test((await fetchPage(blood, carolCookie, "/settings")).body),
  };
  results.add({ name: "dropped:proof", equal: proves.bloodSettingsHasCloud === false && proves.bloodSettingsHasSubscriptions === false && proves.bloodOnboardingHasSubscriptions === false && proves.bloodLoginHasForgot === false, detail: JSON.stringify(proves), extra: proves });

  // Collect awkward-looking snippets for the report (manual review).
  const awkward = [];
  for (const [name, t] of Object.entries(texts)) {
    for (const re of [/[^.]*(?:ChatGPT|Claude|subscription|API key is needed|No email sent|shown only now|Forgot|Recovery|Cloud sync)[^.]*\.?/gi]) {
      let m;
      while ((m = re.exec(t.text))) {
        const s = m[0].replace(/\s+/g, " ").trim();
        if (s.length > 4) awkward.push({ page: name, text: s.slice(0, 260) });
      }
    }
  }
  // Verify the expired verify-email page's instruction to use Settings, when
  // Settings has no recovery email UI in the no-mail build.
  const verifyPage = texts["verify-expired"]?.text || "";
  const settingsCarol = texts["settings-carol"]?.text || "";
  const verifyCheck = {
    verifyExpiredSaysSendFromSettings: /Send a new link from Settings/.test(verifyPage),
    settingsHasRecoveryEmail: /Recovery email/i.test(settingsCarol),
  };
  fs.writeFileSync(path.join(results.dir, "awkward-texts.json"), JSON.stringify({ awkward, verifyCheck }, null, 2));
  results.finish({ pages: pages.length, awkward: awkward.length, verifyCheck });
}

main().catch((e) => { console.error(e); process.exit(1); });
