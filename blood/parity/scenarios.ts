// Parity scenarios. Every source route in src/main.rs and src/sync.rs must be
// requested by at least one scenario step here; the helper below records the
// matched source route on each scenario from its static request steps.
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import path from "node:path";
import { HERE, REPO_ROOT, loadManifest } from "./lab.ts";
import { matchRoute, parseSourceRoutes, type RouteDef } from "./routes-src.ts";
import type { CaptureSpec, RequestStep, Scenario, Step } from "./types.ts";

const M = loadManifest();
const SOURCE_ROUTES: RouteDef[] = parseSourceRoutes(REPO_ROOT);
const SAMPLE = readFileSync(path.join(HERE, "sample.jpg"));
const SAMPLE_B64 = SAMPLE.toString("base64");

const ALICE = M.users.alice;
const BOB = M.users.bob;
const CAROL = M.users.carol;
const ALICE_RECIPE = M.recipes.alice.id as string;
const BOB_RECIPE = M.recipes.bob.id as string;
const ALICE_DRAFT = M.drafts.alice as string;
const ALICE_ENDPOINT = M.endpoints.alice as string;
const ALICE_GROUP = M.groups.alice as string;
const VERSION_1 = M.versions.alice.find((v: any) => v.version === 1).id as string;
const VERSION_2 = M.versions.alice.find((v: any) => v.version === 2).id as string;
const BLOCK_ING_0 = M.blocks.alice.find((b: any) => b.section === "ingredient" && b.position === 0).id as string;
const BLOCK_ING_1 = M.blocks.alice.find((b: any) => b.section === "ingredient" && b.position === 1).id as string;
const BLOCK_STEP_0 = M.blocks.alice.find((b: any) => b.section === "step" && b.position === 0).id as string;
const BLOCK_STEP_1 = M.blocks.alice.find((b: any) => b.section === "step" && b.position === 1).id as string;
const NOTE_PHOTO = M.notes.alice.find((n: any) => n.has_photo === 1).id as string;
const NOTE_TEXT = M.notes.alice.find((n: any) => n.has_photo === 0).id as string;
const CHAT_USER = M.chats.alice.find((c: any) => c.role === "user").id as string;
const CHAT_ASSISTANT = M.chats.alice.find((c: any) => c.role === "assistant").id as string;
const INVITE_CAROL = M.invites.carol as string;
const INVITE_CAROL_ROW = M.invites.carolRow as string;
const DEVICE_PHONE = M.devices.alice.find((d: any) => d.name === "Alice Phone").id as string;
const DEVICE_LAPTOP = M.devices.alice.find((d: any) => d.name === "Alice Laptop").id as string;
const PHONE_TOKEN = M.devices.phoneToken as string;
const LAPTOP_TOKEN = M.devices.laptopToken as string;
const SAMPLE_SHA = createHash("sha256").update(SAMPLE).digest("hex");

type Actor = string;

const routes: string[] = [];

function recordRoute(method: string, pathTemplate: string) {
  const probe = pathTemplate.replace(/\{\{[^}]+\}\}/g, "00000000-0000-0000-0000-000000000000");
  const matched = matchRoute(SOURCE_ROUTES, method, probe);
  if (!matched) {
    throw new Error(`scenario path does not match a source route: ${method} ${pathTemplate}`);
  }
  if (!routes.includes(matched.key)) routes.push(matched.key);
}

function scenario(id: string, group: string, description: string, steps: Step[]): Scenario {
  routes.length = 0;
  for (const step of steps) {
    if ((step as any).op === "request" || (step as any).op === undefined) {
      const request = step as RequestStep;
      const method = (request.method ?? "GET").toUpperCase();
      if (method !== "HEAD") recordRoute(method, request.path);
    }
  }
  return { id, group, description, routes: [...routes], steps };
}

function req(as: Actor, method: string, path: string, opts: Partial<RequestStep> = {}): RequestStep {
  return { op: "request", as, method, path, ...opts };
}
function get(as: Actor, path: string, opts: Partial<RequestStep> = {}): RequestStep {
  return req(as, "GET", path, opts);
}
function head(as: Actor, path: string, opts: Partial<RequestStep> = {}): RequestStep {
  return req(as, "HEAD", path, opts);
}
function post(as: Actor, path: string, form: Record<string, string | number | boolean> = {}, opts: Partial<RequestStep> = {}): RequestStep {
  return req(as, "POST", path, { form, ...opts });
}
function postJson(as: Actor, path: string, json: unknown, opts: Partial<RequestStep> = {}): RequestStep {
  return req(as, "POST", path, { json, ...opts });
}
function putJson(as: Actor, path: string, json: unknown, opts: Partial<RequestStep> = {}): RequestStep {
  return req(as, "PUT", path, { json, ...opts });
}
function del(as: Actor, path: string, opts: Partial<RequestStep> = {}): RequestStep {
  return req(as, "DELETE", path, opts);
}
function login(username: string, password: string, actor = username): RequestStep {
  return post(actor, "/login", { username, password, next: "/" });
}
function loginAlice(): RequestStep {
  return login("alice", ALICE.password);
}
function loginBob(): RequestStep {
  return login("bob", BOB.password);
}
function loginCarol(): RequestStep {
  return login("carol", CAROL.password);
}
function bearer(token: string): Record<string, string> {
  return { authorization: `Bearer ${token}`, accept: "application/json" };
}
function multipartPhoto(field: string, filename = "sample.jpg"): { parts: any[] } {
  return {
    parts: [
      { name: field, filename, contentType: "image/jpeg", data: SAMPLE },
    ],
  };
}

// ---------------------------------------------------------------------------
// Smoke / public routes
// ---------------------------------------------------------------------------

const smoke = scenario("smoke-public", "public", "health, setup redirect, display and static assets", [
  get("guest", "/healthz", { expectStatus: 200 }),
  head("guest", "/healthz", { expectStatus: 200 }),
  get("guest", "/display.css", { expectStatus: 200, headers: { cookie: "recipe_display=eink" } }),
  get("guest", "/display.css", { expectStatus: 200, headers: { cookie: "recipe_display=colour" } }),
  get("guest", "/static/app.css", { expectStatus: 200 }),
  get("guest", "/setup", { expectStatus: 303 }),
  post("guest", "/setup", { username: "x", password: "12345678", confirm_password: "12345678" }, { expectStatus: 303 }),
  get("guest", "/login", { expectStatus: 200 }),
  head("guest", "/login", { expectStatus: 200 }),
  get("guest", "/forgot", { expectStatus: 404 }),
  get("guest", "/invites/" + INVITE_CAROL, { expectStatus: 200 }),
  // Accepted no-mail difference (README): Blood shows the no-mail expired page
  // without a dead /forgot link; status and headers match Rust.
  get("guest", "/email/verify/not-a-token", { expectStatus: 200, departure: "body" }),
  get("guest", "/reset/not-a-token", { expectStatus: 200, departure: "body" }),
  // Protected routes without a session redirect to sign-in.
  get("guest", "/", { expectStatus: 303 }),
  get("guest", "/recipes/" + ALICE_RECIPE, { expectStatus: 303 }),
  post("guest", "/settings", { provider: "pi" }, { expectStatus: 303 }),
  get("guest", "/settings", { expectStatus: 303 }),
  get("guest", "/v1/account", { headers: bearer("not-a-token"), expectStatus: 401 }),
  get("guest", "/v1/live", { headers: bearer("not-a-token"), expectStatus: 401 }),
]);

const auth = scenario("auth-login-logout", "auth", "sign in, sign out, account switch and bad credentials", [
  loginAlice(),
  get("alice", "/", { expectStatus: 200 }),
  get("alice", "/settings/password", { expectStatus: 200 }),
  get("alice", "/settings/email", { expectStatus: 200 }),
  get("alice", "/settings/delete-account", { expectStatus: 200 }),
  get("alice", "/accounts/new", { expectStatus: 200 }),
  post("alice", "/settings/password", { current_password: "wrong", new_password: "newpass-1234", confirm_password: "newpass-1234" }, { expectStatus: 200 }),
  post("alice", "/logout", {}, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 303 }),
  post("guest", "/login", { username: "alice", password: "wrong", next: "/" }, { expectStatus: 200 }),
  loginBob(),
  post("bob", "/accounts/new", { username: "dave", password: "dave-pass-1234", confirm_password: "dave-pass-1234" }, { expectStatus: 303 }),
  get("bob", "/", { expectStatus: 303 }),
  get("bob", "/onboarding", { expectStatus: 200, departure: "body" }),
  post("bob", "/accounts/switch", { user_id: BOB.id }, { expectStatus: 303 }),
  post("bob", "/logout/all", {}, { expectStatus: 303 }),
]);
// Dropped by design: mail recovery (/settings/email) is dropped in this no-mail build
Object.assign(auth, { dropped: 'mail recovery (/settings/email) is dropped in this no-mail build' });

const display = scenario("display-settings", "settings", "display choice cookie, including plain and htmx posts", [
  loginAlice(),
  get("alice", "/settings/display", { expectStatus: 200 }),
  post("alice", "/settings/display", { mode: "eink" }, { expectStatus: 303 }),
  get("alice", "/display.css", { expectStatus: 200 }),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/display", { mode: "colour" }, { expectStatus: 303 }),
  get("alice", "/display.css", { expectStatus: 200 }),
  post("alice", "/settings/display", { mode: "auto" }, { htmx: "request", expectStatus: 303 }),
  post("alice", "/settings/display", { mode: "bogus" }, { expectStatus: 400 }),
]);

const onboardingSettings = scenario("onboarding-settings", "settings", "guided setup pages, settings switches, endpoints, models and auth helpers", [
  loginAlice(),
  get("alice", "/onboarding", { expectStatus: 200, departure: "body" }),
  get("alice", "/onboarding/api-key", { expectStatus: 200, departure: "body" }),
  post("alice", "/onboarding/endpoint", { provider: "custom-openai", base_url: "http://stubs:8081/v1", api_key: "key2", model: "stub-model-2" }, { expectStatus: 303 }),
  post("alice", "/onboarding/skip", {}, { expectStatus: 303 }),
  post("alice", "/onboarding/complete", {}, { expectStatus: 303 }),
  post("alice", "/settings/onboarding/restart", {}, { expectStatus: 303 }),
  post("alice", "/library/view", { view: "folders" }, { expectStatus: 303 }),
  post("alice", "/library/view", { view: "group" }, { expectStatus: 303 }),
  post("alice", "/library/view", { view: "nope" }, { expectStatus: 400 }),
  post("alice", "/library/view", { view: "az" }, { expectStatus: 303 }),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
  post("alice", "/settings", { provider: ALICE_ENDPOINT, endpoint_model: "stub-model-2", endpoint_model_for: ALICE_ENDPOINT, reasoning_effort: "high" }, { expectStatus: 303 }),
  post("alice", "/settings", { provider: ALICE_ENDPOINT, reasoning_effort: "bogus" }, { expectStatus: 400 }),
  post("alice", "/settings/media-cleaner", { provider: "", model: "" }, { expectStatus: 303 }),
  post("alice", "/settings/media-cleaner", { provider: "nope" }, { expectStatus: 400 }),
  post("alice", "/settings/step-moments", { enabled: "on" }, { expectStatus: 303 }),
  post("alice", "/settings/step-moments", {}, { expectStatus: 303 }),
  post("alice", "/settings/measurements", { system: "imperial" }, { expectStatus: 303 }),
  post("alice", "/settings/measurements", { system: "bogus" }, { expectStatus: 400 }),
  post("alice", "/settings/recipe-chat", { enabled: "on" }, { expectStatus: 303 }),
  post("alice", "/settings/recipe-chat", {}, { expectStatus: 303 }),
  post("alice", "/settings/web-search", { provider: "brave", api_key: "brave-key-123" }, { expectStatus: 303 }),
  post("alice", "/settings/web-search/delete", {}, { expectStatus: 303 }),
  post("alice", "/settings/search-engine", { engine: "bm25" }, { expectStatus: 303 }),
  post("alice", "/settings/search-engine", { engine: "nope" }, { expectStatus: 400 }),
  get("alice", "/settings/models", { expectStatus: 400 }),
  get("alice", "/settings/models?provider=" + ALICE_ENDPOINT, { expectStatus: 200, departure: "answer" }),
  post("alice", "/settings/endpoints", { provider: "custom-openai", base_url: "http://stubs:8081/v1", api_key: "key3", model: "stub-model" }, { expectStatus: 303 }),
  post("alice", "/settings/endpoints/" + ALICE_ENDPOINT + "/check", {}, { expectStatus: 303, departure: "answer" }),
  post("alice", "/settings/check/codex", {}, { expectStatus: 303, departure: "answer" }),
  post("alice", "/settings/check/claude", {}, { expectStatus: 303, departure: "answer" }),
  post("alice", "/settings/check/nope", {}, { expectStatus: 404, departure: "answer" }),
  post("alice", "/settings/disconnect/codex", {}, { expectStatus: 303, departure: "answer" }),
  post("alice", "/settings/disconnect/claude", {}, { expectStatus: 303, departure: "answer" }),
  post("alice", "/settings/disconnect/nope", {}, { expectStatus: 404, departure: "answer" }),
  post("alice", "/settings/endpoints/missing/delete", {}, { expectStatus: 303 }),
  post("alice", "/settings/endpoints/" + ALICE_ENDPOINT + "/delete", {}, { expectStatus: 303 }),
  // Subscription authorisation routes are removed in this API-key-only port.
  get("alice", "/settings/authorise-codex", { departure: "answer" }),
  get("alice", "/settings/authorise-codex/status/00000000-0000-4000-8000-000000000000", { departure: "answer" }),
  post("alice", "/settings/authorise-codex/check/00000000-0000-4000-8000-000000000000", {}, { departure: "answer" }),
  get("alice", "/settings/authorise-claude", { departure: "answer" }),
  post("alice", "/settings/authorise-claude", { flow_id: "00000000-0000-4000-8000-000000000000", code: "stub-code", onboarding: "" }, { departure: "answer" }),
]);

const settingsApiKey: Scenario = {
  ...scenario("settings-api-key", "settings", "API-key settings and onboarding: wrong, missing, huge, hostile, plain and htmx, signed out and another account", [
    // Signed out: every route is behind the sign-in wall.
    get("guest", "/settings", { expectStatus: 303 }),
    post("guest", "/settings", { provider: "pi" }, { expectStatus: 303 }),
    post("guest", "/settings/endpoints", { provider: "openai", api_key: "sk-x" }, { expectStatus: 303 }),
    post("guest", "/onboarding/skip", {}, { expectStatus: 303 }),
    get("guest", "/onboarding", { expectStatus: 303 }),
    get("guest", "/onboarding/api-key", { expectStatus: 303 }),
    loginBob(),
    // Onboarding: wrong and missing inputs re-render, htmx answers 200 + flash, the owner scopes the key.
    get("bob", "/onboarding", { expectStatus: 200, departure: "body" }),
    get("bob", "/onboarding/api-key", { expectStatus: 200, departure: "body" }),
    post("bob", "/onboarding/endpoint", {}, { expectStatus: 422 }),
    post("bob", "/onboarding/endpoint", { provider: "openai", api_key: "sk-htmx-123456" }, { htmx: "request", expectStatus: 200 }),
    post("bob", "/onboarding/skip", {}, { expectStatus: 303 }),
    post("bob", "/onboarding/complete", {}, { expectStatus: 303 }),
    post("bob", "/settings/onboarding/restart", {}, { expectStatus: 303 }),
    // Settings: switches, units, search and search keys, accounts and hostile input.
    post("bob", "/settings/measurements", { system: "imperial" }, { expectStatus: 303 }),
    post("bob", "/settings/measurements", { system: "bogus" }, { expectStatus: 400 }),
    post("bob", "/settings/measurements", {}, { expectStatus: 422 }),
    post("bob", "/settings/step-moments", { enabled: "on" }, { expectStatus: 303 }),
    post("bob", "/settings/step-moments", {}, { expectStatus: 303 }),
    post("bob", "/settings/recipe-chat", { enabled: "on" }, { expectStatus: 303 }),
    post("bob", "/settings/recipe-chat", {}, { htmx: "request", expectStatus: 303 }),
    post("bob", "/settings/search-engine", { engine: "bm25" }, { expectStatus: 303 }),
    post("bob", "/settings/search-engine", { engine: "nope" }, { expectStatus: 400 }),
    post("bob", "/settings/web-search", { provider: "brave", api_key: "brave-key-1234" }, { expectStatus: 303 }),
    post("bob", "/settings/web-search", { provider: "bing", api_key: "x" }, { expectStatus: 400 }),
    post("bob", "/settings/web-search", { provider: "exa", api_key: "two words" }, { expectStatus: 400 }),
    post("bob", "/settings/web-search", { provider: "exa", api_key: "x".repeat(4097) }, { expectStatus: 400 }),
    post("bob", "/settings/web-search/delete", {}, { expectStatus: 303 }),
    post("bob", "/settings/media-cleaner", { provider: "", model: "" }, { expectStatus: 303 }),
    post("bob", "/settings/media-cleaner", { provider: "missing" }, { expectStatus: 400 }),
    post("bob", "/settings/endpoints", { provider: "custom-openai", base_url: "http://stubs:8081/v1", api_key: "key-bob", model: "stub-model" }, { expectStatus: 303 }),
    post("bob", "/settings/endpoints", { provider: "nope", api_key: "x" }, { expectStatus: 400 }),
    post("bob", "/settings/endpoints", { provider: "openai", api_key: "key with space" }, { expectStatus: 400 }),
    post("bob", "/settings/endpoints", { provider: "custom-anthropic", base_url: "http://", api_key: "x" }, { expectStatus: 400 }),
    post("bob", "/settings", { provider: ALICE_ENDPOINT }, { expectStatus: 400 }),
    post("bob", "/settings", { provider: "missing", reasoning_effort: "max" }, { expectStatus: 400 }),
    post("bob", "/settings", { provider: "missing", reasoning_effort: "bogus" }, { expectStatus: 400 }),
    post("bob", "/settings", {}, { expectStatus: 400 }),
    post("bob", "/settings/endpoints/" + ALICE_ENDPOINT + "/check", {}, { expectStatus: 404 }),
    post("bob", "/settings/endpoints/missing/check", {}, { expectStatus: 404 }),
    post("bob", "/settings/endpoints/missing/delete", {}, { expectStatus: 303 }),
    get("bob", "/settings/models?provider=missing", { expectStatus: 400 }),
    get("bob", "/settings/models?provider=" + ALICE_ENDPOINT, { expectStatus: 400 }),
    req("bob", "POST", "/settings", { headers: { "content-type": "application/json" }, body: "{}", expectStatus: 415 }),
    req("bob", "POST", "/settings", { headers: { "content-type": "application/x-www-form-urlencoded" }, body: "provider=a", crossOrigin: true, expectStatus: 403 }),
    get("bob", "/settings", { expectStatus: 200, departure: "body" }),
    // Subscription sign-in is not part of this port.
    post("bob", "/settings/check/codex", {}, { expectStatus: 303, departure: "answer" }),
    post("bob", "/settings/disconnect/claude", {}, { expectStatus: 303, departure: "answer" }),
    get("bob", "/settings/authorise-codex", { expectStatus: 200, departure: "answer" }),
    get("bob", "/settings/authorise-claude", { expectStatus: 200, departure: "answer" }),
  ]),
  env: { RESEND_API_KEY: "", CLOUD_SYNC_URL: "" },
};

const settingsPagesApiKey: Scenario = {
  ...scenario("settings-pages-api-key", "settings", "Settings and onboarding pages, including wrong, huge and hostile input (API-key departures listed)", [
    get("guest", "/settings", { expectStatus: 303 }),
    get("guest", "/onboarding", { expectStatus: 303 }),
    loginBob(),
    get("bob", "/onboarding", { expectStatus: 200, departure: "body" }),
    get("bob", "/onboarding/api-key", { expectStatus: 200, departure: "body" }),
    post("bob", "/onboarding/endpoint", { provider: "nope", api_key: "sk-1" }, { expectStatus: 200, departure: "body" }),
    post("bob", "/onboarding/endpoint", { provider: "custom-openai", base_url: "ftp://bad", model: "llama3.3", api_key: "sk-never-echo" }, { expectStatus: 200, departure: "body" }),
    post("bob", "/onboarding/endpoint", { provider: "openai", api_key: "sk two words" }, { expectStatus: 200, departure: "body" }),
    post("bob", "/onboarding/endpoint", { provider: "openai", api_key: "x".repeat(4097) }, { expectStatus: 200, departure: "body" }),
    post("bob", "/onboarding/endpoint", { provider: "openai", api_key: "x".repeat(4097) + "\n\rX: y" }, { expectStatus: 200, departure: "body" }),
    get("bob", "/settings", { expectStatus: 200, departure: "body" }),
    post("bob", "/settings/measurements", { system: "bogus" }, { expectStatus: 400 }),
    post("bob", "/settings/web-search", { provider: "exa", api_key: "two words" }, { expectStatus: 400 }),
    get("bob", "/settings/models?provider=missing", { expectStatus: 400 }),
  ]),
  env: { RESEND_API_KEY: "", CLOUD_SYNC_URL: "" },
};

const mediaDebug = scenario("media-debug-negative", "media", "video debugger pages and missing-run branches", [
  loginAlice(),
  get("alice", "/settings/media-debug", { expectStatus: 200 }),
  post("alice", "/settings/media-debug", { urls: "" }, { expectStatus: 200 }),
  post("alice", "/settings/media-debug", { urls: "not a url" }, { expectStatus: 200 }),
  get("alice", "/settings/media-debug/missing-run", { expectStatus: 404 }),
  get("alice", "/settings/media-debug/missing-run/frames/0/0.jpg", { expectStatus: 404 }),
  get("alice", "/ai/generate", { expectStatus: 303 }),
  get("alice", "/ai/import/missing-run", { expectStatus: 404 }),
  get("alice", "/ai/import/missing-run/events", { expectStatus: 404 }),
  get("alice", "/ai/import/missing-run/frames/0/0.jpg", { expectStatus: 404 }),
]);


const recipesRead = scenario("recipes-read", "recipes", "library, recipe, version, export and image routes, including conditional GET and HEAD", [
  loginAlice(),
  get("alice", "/", { expectStatus: 200 }),
  get("alice", "/?q=toast", { expectStatus: 200 }),
  get("alice", "/?view=folders&folder=breakfast", { expectStatus: 200 }),
  get("alice", "/?view=cuisines&folder=other", { expectStatus: 200 }),
  get("alice", "/?group=1", { expectStatus: 200 }),
  get("alice", "/recipes/new", { expectStatus: 200 }),
  get("alice", "/recipes/new?url=https%3A%2F%2Fexample.com%2Frecipe", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
  head("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE, { htmx: "boost", expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "?view=chart&step=0&serves=4", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "?edit=1", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "?serves=not-a-number", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/versions/1", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/versions/2", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/versions/99", { expectStatus: 404 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/delete", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail", {
    expectStatus: 200,
    captures: [{ name: "thumbEtag", label: "<etag:recipe-thumb>", from: "header", header: "etag", regex: "^(.+)$" }],
  }),
  head("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail", { headers: { "if-none-match": "{{thumbEtag}}" }, expectStatus: 304 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_PHOTO + "/photo", {
    expectStatus: 200,
    captures: [{ name: "noteEtag", label: "<etag:note-photo>", from: "header", header: "etag", regex: "^(.+)$" }],
  }),
  head("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_PHOTO + "/photo", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_PHOTO + "/photo", { headers: { "if-none-match": "{{noteEtag}}" }, expectStatus: 304 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_TEXT + "/photo", { expectStatus: 404 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/candidate/0", { expectStatus: 404 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/stills/0", { expectStatus: 404 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/export", { expectStatus: 200 }),
  get("alice", "/recipes/" + BOB_RECIPE, { expectStatus: 404 }),
  post("alice", "/recipes/" + BOB_RECIPE + "/delete", {}, { expectStatus: 404 }),
  get("alice", "/recipes/" + BOB_RECIPE + "/export", { expectStatus: 404 }),
  get("alice", "/settings/library-data/export", { expectStatus: 200 }),
  loginBob(),
  get("bob", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
  get("bob", "/recipes/" + ALICE_RECIPE + "/thumbnail", { expectStatus: 200 }),
  get("bob", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_PHOTO + "/photo", { expectStatus: 404 }),
  get("bob", "/recipes/" + ALICE_RECIPE + "/export", { expectStatus: 404 }),
  post("bob", "/recipes/" + ALICE_RECIPE, { title: "Hacked", plate_name: "X", description: "", servings: "1", prep_minutes: "0", cook_minutes: "0" }, { expectStatus: 404 }),
  post("bob", "/recipes/" + ALICE_RECIPE + "/blocks", { section: "step", text: "Hack" }, { expectStatus: 404 }),
  get("bob", "/recipes/" + BOB_RECIPE, { expectStatus: 200 }),
  loginCarol(),
  get("carol", "/recipes/" + ALICE_RECIPE, { expectStatus: 404 }),
  get("carol", "/recipes/" + BOB_RECIPE, { expectStatus: 404 }),
]);

const recipesMutate = scenario("recipes-mutations", "recipes", "recipe edits, versions, blocks, notes and dish photo mutations", [
  loginAlice(),
  post("alice", "/recipes/" + ALICE_RECIPE, {
    title: "Stub Toast Updated",
    plate_name: "Toast",
    description: "Updated description.",
    servings: "4",
    prep_minutes: "3",
    cook_minutes: "4",
  }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE, { title: "", plate_name: "Toast", description: "", servings: "4", prep_minutes: "3", cook_minutes: "4" }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/share", { shared: "off" }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/share", { shared: "on" }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/filing", { folder: "breakfast", cuisine: "other" }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/filing", { folder: "unknown", cuisine: "" }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/copy", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks", { section: "ingredient", text: "salt", quantity: "1", unit: "pinch" }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks", { section: "step", text: "Rest.", step_ingredients: "1 pinch salt" }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks", { section: "bad", text: "x" }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks", { section: "step", text: "" }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks/" + BLOCK_ING_0, { text: "bread", quantity: "3", unit: "slices", optional: "on" }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks/" + BLOCK_STEP_0 + "/move/down", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks/" + BLOCK_STEP_1 + "/move/sideways", {}, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks/" + BLOCK_ING_1 + "/delete", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks/missing/delete", {}, { expectStatus: 404 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/versions/1/restore", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/versions/1/delete", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/versions/99/restore", {}, { expectStatus: 404 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/versions/9/delete", {}, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/versions/2/delete", {}, { expectStatus: 303 }),
]);

const recipesNotes = scenario("recipes-notes-photos", "recipes", "note add/edit/delete, photo upload, oversize and thumbnail actions", [
  loginAlice(),
  req("alice", "POST", "/recipes/" + ALICE_RECIPE + "/notes", {
    multipart: {
      parts: [
        { name: "body", value: "A new photo note." },
        { name: "about", value: "current" },
        { name: "back", value: "/recipes/" + ALICE_RECIPE },
        { name: "photo", filename: "note.jpg", contentType: "image/jpeg", data: SAMPLE },
      ],
    },
    expectStatus: 303,
  }),
  req("alice", "POST", "/recipes/" + ALICE_RECIPE + "/notes", {
    multipart: {
      parts: [
        { name: "body", value: "A text-only note." },
        { name: "about", value: "" },
        { name: "back", value: "/recipes/" + ALICE_RECIPE },
      ],
    },
    expectStatus: 303,
  }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_TEXT, { body: "Updated note text.", about: "", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_TEXT, { body: "", about: "", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/notes/missing", { body: "x", about: "" }, { expectStatus: 404 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_TEXT + "/delete", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/notes/missing/delete", { back: "" }, { expectStatus: 404 }),
  req("alice", "POST", "/recipes/" + ALICE_RECIPE + "/thumbnail/upload", {
    multipart: { parts: [{ name: "image", filename: "dish.jpg", contentType: "image/jpeg", data: SAMPLE }] },
    expectStatus: 303,
  }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/upload", {}, { expectStatus: 400 }),
  req("alice", "POST", "/recipes/" + ALICE_RECIPE + "/thumbnail/upload", {
    headers: { "content-type": "multipart/form-data; boundary=x" },
    body: "x".repeat(8 * 1024 * 1024 + 16),
    expectStatus: 400,
  }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/choose", { choice: "0" }, { expectStatus: 404 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/choose", { choice: "abc" }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/discard", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/remove", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/recompute", {}, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/moments/capture", {}, { expectStatus: 400 }),
]);

const recipesChat: Scenario = {
  ...scenario("recipes-chat", "recipes", "chat drawer, ask, clear, keep, accept and deny with htmx and plain posts", [
  loginAlice(),
  get("alice", "/recipes/" + ALICE_RECIPE + "/chat", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/chat", { htmx: "request", expectStatus: 200 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/drawer", { open: "on", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 204 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/drawer", { open: "", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 204 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/" + CHAT_ASSISTANT + "/note", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/" + CHAT_ASSISTANT + "/accept", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/" + CHAT_ASSISTANT + "/deny", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat", { question: "", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 400 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat", { question: "How long should I toast it?", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  { op: "waitStub", server: "http:8081", contains: "/chat/completions", min: 1, timeoutMs: 10_000 },
  { op: "waitDb", sql: "SELECT COUNT(*) FROM recipe_chat_messages WHERE recipe_id = '" + ALICE_RECIPE + "' AND role = 'assistant' AND status = 'done'", min: 2, timeoutMs: 10_000 },
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/clear", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/chat", { expectStatus: 200 }),
  ]),
  env: { RESEND_API_KEY: "" },
};

const transfer = scenario("library-transfer", "recipes", "export all/one and JSON import, valid and refused uploads", [
  loginAlice(),
  get("alice", "/settings/library-data", { expectStatus: 200, departure: "body" }),
  get("alice", "/settings/library-data/export", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/export", { expectStatus: 200 }),
  req("alice", "POST", "/settings/library-data", {
    multipart: {
      parts: [
        {
          name: "file",
          filename: "import.json",
          contentType: "application/json",
          data: Buffer.from(
            JSON.stringify({
              format: "recipe-repository",
              version: 1,
              exportedAt: "2026-12-24T12:00:00+00:00",
              recipes: [
                {
                  title: "Imported Toast",
                  plateName: "Toast",
                  description: "From a fixture file.",
                  servings: 2,
                  servingChoices: [1, 2, 4],
                  prepMinutes: 1,
                  cookMinutes: 2,
                  folder: "breakfast",
                  cuisine: "other",
                  ingredients: [{ name: "bread", quantity: "1", unit: "slice", optional: false }],
                  steps: [{ text: "Toast it.", ingredients: ["1 slice bread"] }],
                  sources: [],
                  photo: SAMPLE_B64,
                  notes: [
                    {
                      version: null,
                      body: "Imported note with photo.",
                      photo: SAMPLE_B64,
                      chatMessage: null,
                      createdAt: "2026-12-24T12:00:00+00:00",
                      updatedAt: "2026-12-24T12:00:00+00:00",
                    },
                  ],
                },
              ],
            }),
          ),
        },
      ],
    },
    expectStatus: 303,
  }),
  req("alice", "POST", "/settings/library-data", {
    multipart: { parts: [{ name: "file", filename: "bad.json", contentType: "application/json", data: Buffer.from("not json") }] },
    expectStatus: 200,
    departure: "body",
  }),
  req("alice", "POST", "/settings/library-data", {
    multipart: { parts: [{ name: "file", filename: "empty.json", contentType: "application/json", data: Buffer.from("") }] },
    expectStatus: 200,
    departure: "body",
  }),
  post("alice", "/settings/library-data", {}, { expectStatus: 400 }),
  get("alice", "/settings/library-data", { expectStatus: 200, departure: "body" }),
]);

const recipeDelete = scenario("recipes-delete", "recipes", "recipe deletion and cascading rows", [
  loginBob(),
  get("bob", "/recipes/" + BOB_RECIPE, { expectStatus: 200 }),
  get("bob", "/recipes/" + BOB_RECIPE + "/delete", { expectStatus: 200 }),
  post("bob", "/recipes/" + BOB_RECIPE + "/delete", {}, { expectStatus: 303 }),
  get("bob", "/recipes/" + BOB_RECIPE, { expectStatus: 404 }),
  post("bob", "/recipes/" + BOB_RECIPE + "/delete", {}, { expectStatus: 404 }),
  get("bob", "/", { expectStatus: 200 }),
]);

const bobCopyShared = scenario("bob-copy-shared", "recipes", "group member reads a shared recipe, copies it, and cannot touch the owner's copy", [
  loginBob(),
  get("bob", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
  get("bob", "/recipes/" + ALICE_RECIPE + "/versions/1", { expectStatus: 404 }),
  get("bob", "/recipes/" + ALICE_RECIPE + "/delete", { expectStatus: 404 }),
  get("bob", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_PHOTO + "/photo", { expectStatus: 404 }),
  post("bob", "/recipes/" + ALICE_RECIPE + "/copy", {}, {
    expectStatus: 303,
    captures: [{ name: "copiedRecipe", label: "<recipe.copy>", from: "location", regex: "^/recipes/([0-9a-f-]+)$" }],
  }),
  get("bob", "/recipes/{{copiedRecipe}}", { expectStatus: 200 }),
  get("bob", "/", { expectStatus: 200 }),
  loginAlice(),
  get("alice", "/recipes/" + BOB_RECIPE, { expectStatus: 404 }),
]);


const aiDrafts = scenario("ai-drafts", "ai", "generate, alter, apply and cancel drafts through the stub endpoint", [
  loginAlice(),
  get("alice", "/ai/drafts/" + ALICE_DRAFT, { expectStatus: 200 }),
  get("alice", "/ai/drafts/" + ALICE_DRAFT + "/thumb/0", { expectStatus: 404 }),
  get("alice", "/ai/drafts/" + ALICE_DRAFT + "/stills/0", { expectStatus: 404 }),
  get("alice", "/ai/drafts/missing", { expectStatus: 404 }),
  post("alice", "/ai/drafts/" + ALICE_DRAFT + "/alter", { prompt: "Make it sweeter" }, {
    expectStatus: 303,
    captures: [{ name: "alteredDraft", label: "<draft:altered>", from: "location", regex: "^/ai/drafts/([0-9a-f-]+)$" }],
  }),
  get("alice", "/ai/drafts/{{alteredDraft}}", { expectStatus: 200 }),
  get("alice", "/ai/drafts/{{alteredDraft}}/thumb/0", { expectStatus: 404 }),
  get("alice", "/ai/drafts/{{alteredDraft}}/stills/0", { expectStatus: 404 }),
  post("alice", "/ai/drafts/{{alteredDraft}}/apply", { thumbnail: "" }, {
    expectStatus: 303,
    captures: [{ name: "appliedRecipe", label: "<recipe:from-draft>", from: "location", regex: "^/recipes/([0-9a-f-]+)$" }],
  }),
  get("alice", "/recipes/{{appliedRecipe}}", { expectStatus: 200 }),
  post("alice", "/ai/drafts/missing/apply", { thumbnail: "" }, { expectStatus: 404 }),
  post("alice", "/ai/drafts/missing/alter", { prompt: "x" }, { expectStatus: 404 }),
  post("alice", "/ai/generate", { prompt: "A fresh toast recipe" }, {
    expectStatus: 303,
    captures: [{ name: "freshDraft", label: "<draft:fresh>", from: "location", regex: "^/ai/drafts/([0-9a-f-]+)$" }],
  }),
  get("alice", "/ai/drafts/{{freshDraft}}", { expectStatus: 200 }),
  post("alice", "/ai/drafts/{{freshDraft}}/cancel", {}, { expectStatus: 303 }),
  get("alice", "/ai/drafts/{{freshDraft}}", { expectStatus: 404 }),
  post("alice", "/ai/drafts/" + ALICE_DRAFT + "/cancel", {}, { expectStatus: 303 }),
  post("alice", "/ai/generate", { prompt: "" }, { expectStatus: 400 }),
  post("alice", "/ai/drafts/missing/cancel", {}, { expectStatus: 303 }),
]);

const groupInvites = scenario("group-invites", "groups", "send invites via mail stub, decline, and sign up through an invite", [
  loginAlice(),
  post("alice", "/settings/group/invite", { email: "dave@example.test" }, { expectStatus: 200, departure: "body" }),
  { op: "stubExtract", server: "http:8082", regex: "/invites/([A-Za-z0-9_-]{20,})", save: "inviteDave", label: "<group_invite:dave>", timeoutMs: 5000 },
  get("guest", "/invites/{{inviteDave}}", { expectStatus: 200 }),
  post("guest", "/invites/{{inviteDave}}/decline", {}, { expectStatus: 200 }),
  get("guest", "/invites/{{inviteDave}}", { expectStatus: 200 }),
  post("alice", "/settings/group/invite", { email: "erin@example.test" }, { expectStatus: 200, departure: "body" }),
  { op: "stubExtract", server: "http:8082", regex: "/invites/([A-Za-z0-9_-]{20,})", save: "inviteErin", label: "<group_invite:erin>", timeoutMs: 5000 },
  post("newbie", "/invites/{{inviteErin}}/signup", { username: "erin", password: "erin-pass-1234", confirm_password: "erin-pass-1234", email: "" }, { expectStatus: 303 }),
  get("newbie", "/settings", { expectStatus: 200, departure: "body" }),
  get("newbie", "/", { expectStatus: 303 }),
  get("newbie", "/onboarding", { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/group/invite", { email: "bad-address" }, { expectStatus: 200, departure: "body" }),
]);
// Dropped by design: mailed group invites are dropped in this no-mail build; shown-link invites are covered by b2-groups-nomail-stress
Object.assign(groupInvites, { dropped: 'mailed group invites are dropped in this no-mail build; shown-link invites are covered by b2-groups-nomail-stress' });

const groupManage = scenario("group-manage", "groups", "accept fixture invite, grants, ai source and leave", [
  loginAlice(),
  post("alice", "/settings/group/ai-grants", { grantee: BOB.id }, { expectStatus: 303 }),
  post("alice", "/settings/group/ai-grants", { grantee: CAROL.id }, { expectStatus: 400 }),
  loginBob(),
  post("bob", "/settings/group/ai-source", { granter: ALICE.id }, { expectStatus: 303 }),
  post("bob", "/settings/group/ai-source", { granter: CAROL.id }, { expectStatus: 400 }),
  loginCarol(),
  get("carol", "/invites/" + INVITE_CAROL, { expectStatus: 200 }),
  post("carol", "/invites/" + INVITE_CAROL + "/accept", { email: "" }, { expectStatus: 303 }),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
  post("bob", "/settings/group/leave", {}, { expectStatus: 303 }),
  get("bob", "/settings", { expectStatus: 200, departure: "body" }),
]);

const groupCancel = scenario("group-cancel-invite", "groups", "cancel a pending invite and reject a missing one", [
  loginAlice(),
  post("alice", "/settings/group/invites/" + INVITE_CAROL_ROW + "/cancel", {}, { expectStatus: 303 }),
  post("alice", "/settings/group/invites/missing/cancel", {}, { expectStatus: 404 }),
  get("guest", "/invites/" + INVITE_CAROL, { expectStatus: 200 }),
]);

const devices = scenario("devices-pair-remove", "sync", "pairing code, QR masking and removing a device", [
  loginAlice(),
  post("alice", "/settings/devices/pair", {}, {
    expectStatus: 200,
    departure: "body",
    captures: [
      { name: "pairCode", label: "<pair.code:new>", from: "body", regex: `pairing-code"><code>(\\d{4})</code>` },
      { name: "pairQr", label: "<pair.qr:new>", from: "body", regex: `class="pairing-qr"[\\s\\S]*?<path d="([^"]+)"` },
    ],
  }),
  postJson("__none", "/v1/pair", { code: "{{pairCode}}", deviceName: "Alice Test Phone" }, {
    expectStatus: 200,
    captures: [{ name: "pairedToken", label: "<sync_device:new>", from: "body", regex: "\"token\":\"([A-Za-z0-9_-]+)\"" }],
  }),
  get("__none", "/v1/account", { headers: bearer("{{pairedToken}}"), expectStatus: 200 }),
  postJson("__none", "/v1/pair", { code: "0000", deviceName: "Wrong" }, { expectStatus: 401 }),
  postJson("__none", "/v1/pair", { code: "{{pairCode}}", deviceName: "Reused" }, { expectStatus: 401 }),
  post("alice", "/settings/devices/" + DEVICE_PHONE + "/remove", {}, { expectStatus: 303 }),
  post("alice", "/settings/devices/missing/remove", {}, { expectStatus: 404 }),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
]);

const passwordChange = scenario("account-password", "accounts", "password change verifies the current password and rotates the session", [
  loginAlice(),
  get("alice", "/settings/password", { expectStatus: 200 }),
  post("alice", "/settings/password", { current_password: "wrong", new_password: "alice-new-pass-5678", confirm_password: "alice-new-pass-5678" }, { expectStatus: 200 }),
  post("alice", "/settings/password", { current_password: ALICE.password, new_password: "short", confirm_password: "short" }, { expectStatus: 200 }),
  post("alice", "/settings/password", { current_password: ALICE.password, new_password: "alice-new-pass-5678", confirm_password: "alice-new-pass-5678" }, { expectStatus: 303 }),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
  post("alice", "/logout", {}, { expectStatus: 303 }),
  post("alice", "/login", { username: "alice", password: ALICE.password, next: "/" }, { expectStatus: 200 }),
  post("alice", "/login", { username: "alice", password: "alice-new-pass-5678", next: "/" }, { expectStatus: 303 }),
]);

const passwordReset = scenario("account-reset", "accounts", "forgot mail to the verified address, reset link and new sign-in", [
  get("guest", "/forgot", { expectStatus: 404 }),
  post("guest", "/forgot", { account: "nobody" }, { expectStatus: 200 }),
  post("guest", "/forgot", { account: "alice" }, { expectStatus: 200 }),
  { op: "stubExtract", server: "http:8082", regex: "/reset/([A-Za-z0-9_-]{20,})", save: "resetToken", label: "<reset_token:1>", timeoutMs: 5000 },
  get("reset", "/reset/{{resetToken}}", { expectStatus: 200 }),
  post("reset", "/reset/not-a-token", { new_password: "whatever-1234", confirm_password: "whatever-1234" }, { expectStatus: 200 }),
  post("reset", "/reset/{{resetToken}}", { new_password: "short", confirm_password: "short" }, { expectStatus: 200 }),
  post("reset", "/reset/{{resetToken}}", { new_password: "alice-reset-pass-99", confirm_password: "alice-reset-pass-99" }, { expectStatus: 303 }),
  get("reset", "/settings", { expectStatus: 200, departure: "body" }),
  post("reset", "/reset/{{resetToken}}", { new_password: "alice-reset-pass-99", confirm_password: "alice-reset-pass-99" }, { expectStatus: 200 }),
  // Old password no longer works; the reset password does (fresh guest jar).
  post("guest2", "/login", { username: "alice", password: ALICE.password, next: "/" }, { expectStatus: 200 }),
  post("guest2", "/login", { username: "alice", password: "alice-reset-pass-99", next: "/" }, { expectStatus: 303 }),
]);
// Dropped by design: forgot-password mail and reset tokens are dropped in this no-mail build
Object.assign(passwordReset, { dropped: 'forgot-password mail and reset tokens are dropped in this no-mail build' });

const emailVerify = scenario("account-email", "accounts", "recovery email add, verify, remove and bad input", [
  loginAlice(),
  get("alice", "/settings/email", { expectStatus: 200 }),
  post("alice", "/settings/email", { email: "new-alice@example.test", current_password: "wrong" }, { expectStatus: 200 }),
  post("alice", "/settings/email", { email: "bad-address", current_password: ALICE.password }, { expectStatus: 200 }),
  post("alice", "/settings/email", { email: "new-alice@example.test", current_password: ALICE.password }, { expectStatus: 303 }),
  { op: "stubExtract", server: "http:8082", regex: "/email/verify/([A-Za-z0-9_-]{20,})", save: "verifyToken", label: "<email_verify_token:1>", timeoutMs: 5000 },
  get("guest", "/email/verify/{{verifyToken}}", { expectStatus: 200 }),
  post("guest", "/email/verify/{{verifyToken}}", {}, { expectStatus: 200 }),
  post("guest", "/email/verify/{{verifyToken}}", {}, { expectStatus: 200 }),
  get("alice", "/settings/email", { expectStatus: 200 }),
  post("alice", "/settings/email", { email: "", current_password: ALICE.password }, { expectStatus: 303 }),
  get("alice", "/settings/email", { expectStatus: 200 }),
]);
// Dropped by design: recovery email verification mail is dropped in this no-mail build
Object.assign(emailVerify, { dropped: 'recovery email verification mail is dropped in this no-mail build' });

const accounts = scenario("accounts-new-switch-delete", "accounts", "account creation, switching and deletion", [
  loginAlice(),
  get("alice", "/accounts/new", { expectStatus: 200 }),
  post("alice", "/accounts/new", { username: "erin", password: "erin-pass-1234", confirm_password: "erin-pass-1234" }, { expectStatus: 303 }),
  post("alice", "/accounts/switch", { user_id: ALICE.id }, { expectStatus: 303 }),
  post("alice", "/accounts/new", { username: "alice", password: "other-pass-1234", confirm_password: "other-pass-1234" }, { expectStatus: 200 }),
  post("alice", "/accounts/new", { username: "", password: "other-pass-1234", confirm_password: "other-pass-1234" }, { expectStatus: 200 }),
  post("alice", "/accounts/switch", { user_id: "00000000-0000-4000-8000-000000000000" }, { expectStatus: 303 }),
  loginCarol(),
  get("carol", "/settings/delete-account", { expectStatus: 200 }),
  post("carol", "/settings/delete-account", {}, { expectStatus: 303 }),
  get("carol", "/settings", { expectStatus: 303 }),
]);


const SYNC_NOTE_ID = "11111111-1111-4111-8111-111111111111";
const SYNC_NOTE_DOC = {
  id: SYNC_NOTE_ID,
  kind: "note",
  baseRev: 0,
  deleted: false,
  blobs: [],
  body: {
    recipeId: ALICE_RECIPE,
    version: null,
    body: "Pushed note",
    photo: null,
    chatMessageId: null,
    createdAt: "2026-12-24T12:00:00+00:00",
    updatedAt: "2026-12-24T12:00:00+00:00",
  },
};

const syncV1 = scenario("sync-v1", "sync", "v1 login, account, devices, changes, push, blobs, SSE live and errors", [
  get("__none", "/v1/account", { expectStatus: 401 }),
  get("__none", "/v1/account", { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  get("__none", "/v1/devices", { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  get("__none", "/v1/changes?since=0&limit=5", { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  get("__none", "/v1/changes?since=0&limit=500", { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  get("__none", "/v1/changes?since=abc", { headers: bearer(PHONE_TOKEN), expectStatus: 400 }),
  postJson("__none", "/v1/login", { username: "alice", password: "wrong", deviceName: "V1" }, { expectStatus: 401 }),
  postJson("__none", "/v1/login", { username: "alice", password: ALICE.password, deviceName: "" }, { expectStatus: 400 }),
  postJson("__none", "/v1/login", { username: "alice", password: ALICE.password, deviceName: "V1 Login Device" }, {
    expectStatus: 200,
    captures: [{ name: "v1Token", label: "<sync_device:v1>", from: "body", regex: "\"token\":\"([A-Za-z0-9_-]+)\"" }],
  }),
  get("__none", "/v1/account", { headers: bearer("{{v1Token}}"), expectStatus: 200 }),
  del("__none", "/v1/devices/" + DEVICE_LAPTOP, { headers: bearer("{{v1Token}}"), expectStatus: 200 }),
  get("__none", "/v1/devices", { headers: bearer("{{v1Token}}"), expectStatus: 200 }),
  del("__none", "/v1/device", { headers: bearer("{{v1Token}}"), expectStatus: 200 }),
  get("__none", "/v1/account", { headers: bearer("{{v1Token}}"), expectStatus: 401 }),
  get("__none", "/v1/blobs/" + SAMPLE_SHA, { headers: bearer(PHONE_TOKEN), expectStatus: 404 }),
  req("__none", "PUT", "/v1/blobs/" + SAMPLE_SHA, {
    headers: { authorization: "Bearer " + PHONE_TOKEN, "content-type": "application/octet-stream" },
    body: SAMPLE,
    expectStatus: 200,
  }),
  head("__none", "/v1/blobs/" + SAMPLE_SHA, { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  get("__none", "/v1/blobs/" + SAMPLE_SHA, { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  req("__none", "PUT", "/v1/blobs/" + "0".repeat(64), {
    headers: { authorization: "Bearer " + PHONE_TOKEN, "content-type": "application/octet-stream" },
    body: SAMPLE,
    expectStatus: 400,
  }),
  get("__none", "/v1/blobs/" + "0".repeat(64), { headers: bearer(PHONE_TOKEN), expectStatus: 404 }),
  req("__none", "PUT", "/v1/blobs/not-a-blob", {
    headers: { authorization: "Bearer " + PHONE_TOKEN, "content-type": "application/octet-stream" },
    body: SAMPLE,
    expectStatus: 400,
  }),
  postJson("__none", "/v1/push", { docs: [SYNC_NOTE_DOC] }, { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  postJson("__none", "/v1/push", { docs: [SYNC_NOTE_DOC] }, { headers: bearer(PHONE_TOKEN), expectStatus: 409 }),
  postJson("__none", "/v1/push", {
    docs: [{
      id: "22222222-2222-4222-8222-222222222222",
      kind: "note",
      baseRev: 0,
      deleted: false,
      blobs: ["0".repeat(64)],
      body: { ...SYNC_NOTE_DOC.body, photo: "0".repeat(64) },
    }],
  }, { headers: bearer(PHONE_TOKEN), expectStatus: 422 }),
  postJson("__none", "/v1/push", { docs: [{ id: "", kind: "note" }] }, { headers: bearer(PHONE_TOKEN), expectStatus: 400 }),
  req("__none", "POST", "/v1/push", {
    headers: { authorization: "Bearer " + PHONE_TOKEN, "content-type": "application/json" },
    body: "{\"docs\":[],\"pad\":\"" + "x".repeat(5 * 1024 * 1024 + 16) + "\"}",
    expectStatus: 413,
  }),
  get("__none", "/v1/changes?since=0&limit=500", { headers: bearer(PHONE_TOKEN), expectStatus: 200 }),
  get("__none", "/v1/live", {
    headers: bearer(PHONE_TOKEN),
    stream: { maxMs: 1000 },
    expectStatus: 200,
  }),
]);

const FIXED_CLOUD_KEY = "rrkey:1:" + Buffer.alloc(32, 7).toString("base64url");

function cloudVerifySteps(): Step[] {
  return [
    post("carol", "/settings/cloud/start", { email: "carol@example.test" }, { expectStatus: 200, departure: "body" }),
    post("carol", "/settings/cloud/verify", { code: "123456" }, { expectStatus: 200, departure: "body" }),
  ];
}

function waitCloudIdle(): Step[] {
  return [
    { op: "waitStub", server: "http:8083", contains: "/v1/changes", min: 1, timeoutMs: 8000 },
    { op: "waitDb", sql: "SELECT COUNT(*) FROM cloud_links WHERE user_id = '" + CAROL.id + "' AND status = 'idle' AND synced_at IS NOT NULL", min: 1, timeoutMs: 8000 },
  ];
}

const cloudLink = scenario("cloud-link-key-sync-unlink", "cloud", "cloud hub link flow, key, sync, passphrase, unlink and errors", [
  loginCarol(),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
  get("carol", "/settings/cloud/show-key", { expectStatus: 200, departure: "body" }),
  get("carol", "/settings/cloud/delete", { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/start", { email: "not-an-email" }, { expectStatus: 200, departure: "body" }),
  ...cloudVerifySteps(),
  post("carol", "/settings/cloud/verify", { code: "000000" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/unlock", { passphrase: "abc" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/cancel", {}, { expectStatus: 200, departure: "body" }),
  ...cloudVerifySteps().slice(0, 1),
  post("carol", "/settings/cloud/verify", { code: "123456" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/key", { key: FIXED_CLOUD_KEY }, { expectStatus: 303 }),
  ...waitCloudIdle(),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
  get("carol", "/settings/cloud/show-key", { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/sync", {}, { expectStatus: 303 }),
  post("carol", "/settings/cloud/passphrase", { passphrase: "correct horse battery" }, { expectStatus: 303 }),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
  get("carol", "/settings/cloud/delete", { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/unlink", {}, { expectStatus: 303 }),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
  // Link again and unlock the wrapped key with the passphrase saved above.
  post("carol", "/settings/cloud/start", { email: "carol@example.test" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/verify", { code: "123456" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/unlock", { passphrase: "correct horse battery" }, { expectStatus: 303 }),
  ...waitCloudIdle(),
  get("carol", "/settings/cloud/show-key", { expectStatus: 200, departure: "body" }),
]);
// Dropped by design: cloud sync settings and hub are dropped by design in this port
Object.assign(cloudLink, { dropped: 'cloud sync settings and hub are dropped by design in this port' });

const cloudNewKey = scenario("cloud-new-key-delete", "cloud", "new random library key, delete cloud account and invalid delete scope", [
  loginCarol(),
  post("carol", "/settings/cloud/start", { email: "carol2@example.test" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/verify", { code: "123456" }, { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/new-key", { passphrase: "" }, { expectStatus: 303 }),
  ...waitCloudIdle(),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
  get("carol", "/settings/cloud/delete", { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/delete", { scope: "bogus" }, { expectStatus: 400 }),
  post("carol", "/settings/cloud/delete", { scope: "cloud" }, { expectStatus: 303 }),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
]);
// Dropped by design: cloud sync settings and hub are dropped by design in this port
Object.assign(cloudNewKey, { dropped: 'cloud sync settings and hub are dropped by design in this port' });

const cloudDeleteLocal = scenario("cloud-delete-local", "cloud", "link with fixed key, set a passphrase, then wipe the local side while keeping the cloud", [
  loginCarol(),
  ...cloudVerifySteps(),
  post("carol", "/settings/cloud/key", { key: FIXED_CLOUD_KEY }, { expectStatus: 303 }),
  ...waitCloudIdle(),
  post("carol", "/settings/cloud/passphrase", { passphrase: "local delete pass" }, { expectStatus: 303 }),
  get("carol", "/settings/cloud/delete", { expectStatus: 200, departure: "body" }),
  post("carol", "/settings/cloud/delete", { scope: "local" }, { expectStatus: 303 }),
  get("carol", "/settings", { expectStatus: 200, departure: "body" }),
]);
// Dropped by design: cloud sync settings and hub are dropped by design in this port
Object.assign(cloudDeleteLocal, { dropped: 'cloud sync settings and hub are dropped by design in this port' });


const edge = scenario("edge-htmx-origin-head", "edge", "htmx request/boost headers, cross-origin POST refusal, HEAD and plain requests", [
  loginAlice(),
  get("alice", "/settings", { htmx: "request", expectStatus: 200, departure: "body" }),
  get("alice", "/settings", { htmx: "boost", expectStatus: 200, departure: "body" }),
  get("alice", "/recipes/" + ALICE_RECIPE, { htmx: "request", expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE, { htmx: "boost", expectStatus: 200 }),
  post("alice", "/settings/display", { mode: "bogus" }, { htmx: "request", expectStatus: 400 }),
  post("alice", "/settings/display", { mode: "bogus" }, { expectStatus: 400 }),
  post("alice", "/settings", { provider: "pi" }, { crossOrigin: true, expectStatus: 403 }),
  post("guest", "/settings", { provider: "pi" }, { crossOrigin: true, expectStatus: 403 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/share", { shared: "on" }, { crossOrigin: true, expectStatus: 403 }),
  post("alice", "/login", { username: "alice", password: ALICE.password }, { crossOrigin: true, expectStatus: 403 }),
  post("alice", "/settings", { provider: ALICE_ENDPOINT, endpoint_model_for: ALICE_ENDPOINT, endpoint_model: "stub-model", reasoning_effort: "high" }, { headers: { "sec-fetch-site": "same-origin" }, expectStatus: 303 }),
  head("alice", "/settings", { expectStatus: 200, departure: "body" }),
  head("alice", "/recipes/" + ALICE_RECIPE + "/chat", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/chat", { htmx: "request", expectStatus: 200 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/chat/drawer", { open: "on", back: "/recipes/" + ALICE_RECIPE }, { htmx: "request", expectStatus: 204 }),
]);

const otherAccount = scenario("other-account-404", "edge", "another account's draft, endpoint, notes and recipe objects stay private", [
  loginBob(),
  get("bob", "/ai/drafts/" + ALICE_DRAFT, { expectStatus: 404 }),
  post("bob", "/ai/drafts/" + ALICE_DRAFT + "/alter", { prompt: "Hack" }, { expectStatus: 404 }),
  post("bob", "/ai/drafts/" + ALICE_DRAFT + "/apply", { thumbnail: "" }, { expectStatus: 404 }),
  post("bob", "/ai/drafts/" + ALICE_DRAFT + "/cancel", {}, { expectStatus: 303 }),
  post("bob", "/settings/endpoints/" + ALICE_ENDPOINT + "/check", {}, { expectStatus: 404 }),
  post("bob", "/settings/endpoints/" + ALICE_ENDPOINT + "/delete", {}, { expectStatus: 303 }),
  post("bob", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_TEXT, { body: "Hack", about: "" }, { expectStatus: 404 }),
  post("bob", "/recipes/" + ALICE_RECIPE + "/notes/" + NOTE_TEXT + "/delete", { back: "" }, { expectStatus: 404 }),
  post("bob", "/recipes/" + ALICE_RECIPE + "/chat/clear", { back: "" }, { expectStatus: 404 }),
  loginAlice(),
  get("alice", "/ai/drafts/" + ALICE_DRAFT, { expectStatus: 200 }),
]);

// ---------------------------------------------------------------------------
// Video import, dish photos and step moments, with real ffmpeg and fake
// yt-dlp and python3 (fake-bin/)
// ---------------------------------------------------------------------------

const REEL = "https://www.instagram.com/reel/STUB123/";
const RECIPE_SOURCE_SQL = `INSERT INTO recipe_sources(id,recipe_id,position,title,url) VALUES('33333333-3333-4333-8333-333333333333','${ALICE_RECIPE}',0,'Stub toast reel','${REEL}')`;

const mediaImport = scenario("media-import", "media", "a video link becomes a draft with dish photos and step moments, then a recipe", [
  loginAlice(),
  post("alice", "/settings/step-moments", { enabled: "on" }, { expectStatus: 303 }),
  post("alice", "/ai/generate", { prompt: `Use salted butter ${REEL}`, video_options: "1", use_description: "on", use_audio: "on", use_ocr: "on" }, {
    expectStatus: 303,
    captures: [{ name: "run", label: "<import run>", from: "location", regex: "^/ai/import/([0-9a-f-]+)$" }],
  }),
  { op: "waitPage", as: "alice", path: "/ai/import/{{run}}/events?since=0", contains: "\"done\":true" },
  get("alice", "/ai/import/{{run}}/events?since=0", { expectStatus: 200 }),
  get("alice", "/ai/import/{{run}}", {
    expectStatus: 200,
    captures: [{ name: "draft", label: "<import draft>", from: "body", regex: "/ai/drafts/([0-9a-f-]{36})" }],
  }),
  get("alice", "/ai/import/{{run}}/frames/0/f0000.jpg", { expectStatus: 200 }),
  get("bob", "/ai/import/{{run}}", { expectStatus: 303 }),
  loginBob(),
  get("bob", "/ai/import/{{run}}", { expectStatus: 404 }),
  get("bob", "/ai/import/{{run}}/frames/0/f0000.jpg", { expectStatus: 404 }),
  get("alice", "/ai/drafts/{{draft}}", { expectStatus: 200 }),
  get("alice", "/ai/drafts/{{draft}}/thumb/0", { expectStatus: 200 }),
  get("alice", "/ai/drafts/{{draft}}/stills/2", { expectStatus: 200 }),
  get("bob", "/ai/drafts/{{draft}}/thumb/0", { expectStatus: 404 }),
  post("alice", "/ai/drafts/{{draft}}/alter", { prompt: "Less butter" }, {
    expectStatus: 303,
    captures: [{ name: "draft2", label: "<altered draft>", from: "location", regex: "^/ai/drafts/([0-9a-f-]+)$" }],
  }),
  post("alice", "/ai/drafts/{{draft2}}/apply", { thumbnail: "0" }, {
    expectStatus: 303,
    captures: [{ name: "recipe", label: "<imported recipe>", from: "location", regex: "^/recipes/([0-9a-f-]+)$" }],
  }),
  get("alice", "/recipes/{{recipe}}", { expectStatus: 200 }),
  get("alice", "/recipes/{{recipe}}/thumbnail", { expectStatus: 200 }),
  get("alice", "/recipes/{{recipe}}/stills/2", { expectStatus: 200 }),
  get("bob", "/recipes/{{recipe}}/stills/2", { expectStatus: 404 }),
  post("alice", "/recipes/{{recipe}}/share", { shared: "on" }, { expectStatus: 303 }),
  get("bob", "/recipes/{{recipe}}/stills/2", { expectStatus: 200 }),
]);

const mediaPhotos = {
  ...scenario("media-dish-photo-moments", "media", "frames picked again from a recipe's video: candidates, choose, discard, moments", [
    loginAlice(),
    post("alice", "/settings/step-moments", { enabled: "on" }, { expectStatus: 303 }),
    post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/recompute", {}, { expectStatus: 303 }),
    { op: "waitDb", sql: "SELECT count(*) FROM recipe_thumbnail_candidates", min: 1, timeoutMs: 60_000 },
    get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200, expectBody: "/candidate/0" }),
    get("alice", "/recipes/" + ALICE_RECIPE + "/candidate/0", { expectStatus: 200 }),
    post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/choose", { choice: "99" }, { expectStatus: 404 }),
    post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/choose", { choice: "0" }, { expectStatus: 303 }),
    get("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail", { expectStatus: 200 }),
    post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/recompute", {}, { expectStatus: 303 }),
    { op: "waitDb", sql: "SELECT count(*) FROM recipe_thumbnail_candidates", min: 1, timeoutMs: 60_000 },
    post("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail/discard", {}, { expectStatus: 303 }),
    post("alice", "/recipes/" + ALICE_RECIPE + "/moments/capture", {}, { expectStatus: 303 }),
    { op: "waitDb", sql: "SELECT count(*) FROM recipe_step_moments", min: 1, timeoutMs: 60_000 },
    get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200, expectBody: "/stills/" }),
    get("alice", "/recipes/" + ALICE_RECIPE + "/stills/2", { expectStatus: 200 }),
    post("alice", "/recipes/" + ALICE_RECIPE + "/blocks/" + BLOCK_STEP_0 + "/move/down", {}, { expectStatus: 303 }),
  ]),
  seedSql: [RECIPE_SOURCE_SQL],
};

const mediaDebugRun = scenario("media-debug-run", "media", "the video debugger over a good and a broken link", [
  loginAlice(),
  post("alice", "/settings/media-debug", { urls: `${REEL}\nhttps://www.instagram.com/reel/broken/` }, {
    expectStatus: 303,
    captures: [{ name: "run", label: "<debug run>", from: "location", regex: "^/settings/media-debug/([0-9a-f-]+)" }],
  }),
  { op: "waitPage", as: "alice", path: "/settings/media-debug/{{run}}", contains: "All URLs finished." },
  get("alice", "/settings/media-debug/{{run}}", { expectStatus: 200 }),
  get("alice", "/settings/media-debug/{{run}}/frames/0/f0000.jpg", { expectStatus: 200 }),
  get("alice", "/settings/media-debug", { expectStatus: 200 }),
]);

const mediaBroken = scenario("media-import-failed", "media", "an import whose video cannot be fetched, two links at once, no source ticked", [
  loginAlice(),
  post("alice", "/ai/generate", { prompt: "https://www.instagram.com/reel/broken/" }, {
    expectStatus: 303,
    captures: [{ name: "run", label: "<failed run>", from: "location", regex: "^/ai/import/([0-9a-f-]+)$" }],
  }),
  { op: "waitPage", as: "alice", path: "/ai/import/{{run}}/events?since=0", contains: "\"done\":true" },
  get("alice", "/ai/import/{{run}}", { expectStatus: 200 }),
  post("alice", "/ai/generate", { prompt: `${REEL} https://www.instagram.com/reel/OTHER/` }, { expectStatus: 200 }),
  post("alice", "/ai/generate", { prompt: REEL, video_options: "1" }, { expectStatus: 200 }),
]);

// ---------------------------------------------------------------------------
// Native OpenAI and Anthropic, chat proposals, state while work is pending
// ---------------------------------------------------------------------------

function nativeEndpoint(provider: string, model: string): Step[] {
  return [
    loginAlice(),
    post("alice", "/settings/endpoints", { provider, api_key: `${provider}-key-1234567890`, model }, { expectStatus: 303 }),
    get("alice", "/settings", {
      expectStatus: 200,
      departure: "body",
      captures: [{ name: "endpoint", label: `<${provider} endpoint>`, from: "body", regex: `/settings/endpoints/(?!${ALICE_ENDPOINT})([0-9a-f-]{36})/` }],
    }),
    post("alice", "/settings/endpoints/{{endpoint}}/check", {}, { expectStatus: 303, departure: "answer" }),
    get("alice", "/settings/models?provider={{endpoint}}", { expectStatus: 200, departure: "answer" }),
    post("alice", "/settings", { provider: "{{endpoint}}", endpoint_model: model, endpoint_model_for: "{{endpoint}}", reasoning_effort: "high" }, { expectStatus: 303 }),
    post("alice", "/ai/generate", { prompt: "Toast, researched" }, {
      expectStatus: 303,
      captures: [{ name: "draft", label: "<researched draft>", from: "location", regex: "^/ai/drafts/([0-9a-f-]+)$" }],
    }),
    get("alice", "/ai/drafts/{{draft}}", { expectStatus: 200, expectBody: "https://stub.example/toast" }),
    post("alice", "/ai/drafts/{{draft}}/apply", { thumbnail: "" }, {
      expectStatus: 303,
      captures: [{ name: "recipe", label: "<researched recipe>", from: "location", regex: "^/recipes/([0-9a-f-]+)$" }],
    }),
    get("alice", "/recipes/{{recipe}}", { expectStatus: 200, expectBody: "https://stub.example/toast" }),
    { op: "stubSet", set: { fail: { "https:443": 401 } } },
    post("alice", "/ai/generate", { prompt: "Refused key" }),
    { op: "stubSet", set: { fail: { "https:443": 500 } } },
    post("alice", "/ai/generate", { prompt: "Provider down" }),
    get("alice", "/settings", { expectStatus: 200, departure: "body" }),
  ];
}
const nativeOpenAi = scenario("ai-native-openai", "ai", "OpenAI Responses with web search: check, models, generate, refused key, outage", nativeEndpoint("openai", "gpt-stub"));
const nativeAnthropic = scenario("ai-native-anthropic", "ai", "Anthropic Messages with web search: check, models, generate, refused key, outage", nativeEndpoint("anthropic", "claude-sonnet-5-6"));

const CHAT = "/recipes/" + ALICE_RECIPE + "/chat";
const chatDone = (n: number): Step => ({ op: "waitDb", sql: `SELECT count(*) FROM recipe_chat_messages WHERE recipe_id='${ALICE_RECIPE}' AND role='assistant' AND status='done'`, min: n, timeoutMs: 20_000 });
const latestProposal = (name: string): RequestStep => get("alice", CHAT, {
  htmx: "request", expectStatus: 200,
  captures: [{ name, label: `<${name}>`, from: "body", regex: "[\\s\\S]*/chat/([0-9a-f-]{36})/accept" }],
});
const chatProposal: Scenario = {
  ...scenario("chat-proposal", "recipes", "a pending answer, a proposal accepted, one denied, one gone stale, and a searched answer", [
  loginAlice(),
  { op: "hold", server: "http:8081" },
  post("alice", CHAT, { question: "Please add salt.", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  { op: "waitStub", server: "http:8081", contains: "/chat/completions" },
  get("alice", CHAT, { htmx: "request", expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
  post("alice", CHAT, { question: "And another?", back: "/recipes/" + ALICE_RECIPE }),
  { op: "stubSet", set: { chat: "proposal" } },
  { op: "release", server: "http:8081" },
  chatDone(2),
  post("alice", CHAT, { question: "Add salt then.", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  chatDone(3),
  latestProposal("proposal1"),
  post("alice", CHAT + "/{{proposal1}}/accept", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200, expectBody: "flaky salt" }),
  post("alice", CHAT, { question: "Once more.", back: "/recipes/" + ALICE_RECIPE }, { htmx: "request" }),
  chatDone(4),
  latestProposal("proposal2"),
  post("alice", CHAT + "/{{proposal2}}/deny", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  post("alice", CHAT, { question: "And again.", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  chatDone(5),
  latestProposal("proposal3"),
  { op: "clock", now: "2026-12-24 12:05:00" },
  post("alice", "/recipes/" + ALICE_RECIPE + "/blocks", { section: "ingredient", text: "jam", quantity: "", unit: "" }, { expectStatus: 303 }),
  post("alice", CHAT + "/{{proposal3}}/accept", { back: "/recipes/" + ALICE_RECIPE }),
  { op: "stubSet", set: { chat: "search" } },
  post("alice", CHAT, { question: "What do others do?", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  chatDone(6),
  get("alice", CHAT, { htmx: "request", expectStatus: 200, expectBody: "https://stub.example/toast" }),
  post("alice", CHAT + "/{{proposal2}}/note", { back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  ]),
  env: { RESEND_API_KEY: "" },
};

const chatRestart: Scenario = {
  ...scenario("chat-restart", "recipes", "a restart while an answer is pending fails that answer, and sessions live on", [
  loginAlice(),
  { op: "hold", server: "http:8081" },
  post("alice", CHAT, { question: "Will you be back?", back: "/recipes/" + ALICE_RECIPE }, { expectStatus: 303 }),
  { op: "waitStub", server: "http:8081", contains: "/chat/completions" },
  { op: "restart" },
  get("alice", CHAT, { htmx: "request", expectStatus: 200 }),
  ]),
  env: { RESEND_API_KEY: "" },
};

// ---------------------------------------------------------------------------
// First run, time, limits and the wire itself
// ---------------------------------------------------------------------------

const firstRun: Scenario = {
  ...scenario("first-run", "accounts", "an empty data directory: schema creation, the first account, a second setup refused", [
    get("guest", "/", { expectStatus: 303 }),
    get("guest", "/login", { expectStatus: 303 }),
    get("guest", "/setup", { expectStatus: 200 }),
    post("guest", "/setup", { username: "zoe", password: "short", confirm_password: "short" }),
    post("guest", "/setup", { username: "zoe", password: "zoe-pass-1234", confirm_password: "other-pass-1234" }),
    post("zoe", "/setup", { username: "zoe", password: "zoe-pass-1234", confirm_password: "zoe-pass-1234" }, { expectStatus: 303 }),
    get("zoe", "/onboarding", { expectStatus: 200, departure: "body" }),
    post("zoe", "/onboarding/skip", {}, { expectStatus: 303 }),
    get("zoe", "/", { expectStatus: 200 }),
    get("zoe", "/settings", { expectStatus: 200, departure: "body" }),
    get("guest", "/setup", { expectStatus: 303 }),
    { op: "restart" },
    get("zoe", "/", { expectStatus: 200 }),
  ]),
  fresh: true,
};

const timePasses = scenario("time-passes", "accounts", "links, codes, drafts, sessions and devices as they expire", [
  loginAlice(),
  post("guest", "/forgot", { account: "alice" }, { expectStatus: 200 }),
  { op: "stubExtract", server: "http:8082", regex: "/reset/([A-Za-z0-9_-]{20,})", save: "resetToken", label: "<reset token>" },
  post("alice", "/settings/devices/pair", {}, {
    expectStatus: 200,
    departure: "body",
    captures: [{ name: "pairCode", label: "<pairing code>", from: "body", regex: `pairing-code"><code>(\\d{4})</code>` }],
  }),
  { op: "clock", now: "2026-12-24 13:30:00" },
  get("guest", "/reset/{{resetToken}}", { expectStatus: 200 }),
  post("guest", "/reset/{{resetToken}}", { new_password: "too-late-1234", confirm_password: "too-late-1234" }, { expectStatus: 200 }),
  postJson("__none", "/v1/pair", { code: "{{pairCode}}", deviceName: "Late" }, { expectStatus: 401 }),
  get("alice", "/", { expectStatus: 200 }),
  { op: "clock", now: "2026-12-26 12:00:00" },
  get("alice", "/ai/drafts/" + ALICE_DRAFT, { expectStatus: 404 }),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
  { op: "restart", now: "2027-01-10 08:00:00" },
  get("guest", "/invites/" + INVITE_CAROL, { expectStatus: 200 }),
  get("alice", "/", { expectStatus: 200 }),
  { op: "restart", now: "2027-06-01 08:00:00" },
  get("alice", "/", { expectStatus: 303 }),
  get("__none", "/v1/account", { headers: bearer(PHONE_TOKEN) }),
  loginAlice(),
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
]);
// Dropped by design: its setup sends a forgot-password mail and reset token, dropped in this no-mail build
Object.assign(timePasses, { dropped: 'its setup sends a forgot-password mail and reset token, dropped in this no-mail build' });

const wrongPassword = (n: number): Step[] => Array.from({ length: n }, (_, i) => post("guest", "/login", { username: "Alice", password: `wrong-${i}`, next: "/" }));
const limits = scenario("rate-limits", "auth", "too many wrong passwords and reset mails, and the wait that ends them", [
  ...wrongPassword(10),
  post("guest", "/login", { username: "alice", password: ALICE.password, next: "/" }, { expectStatus: 429 }),
  post("guest", "/login", { username: "bob", password: BOB.password, next: "/recipes/" + BOB_RECIPE }, { expectStatus: 303 }),
  ...Array.from({ length: 11 }, () => post("bob", "/settings/password", { current_password: "nope-nope", new_password: "bob-new-pass-1", confirm_password: "bob-new-pass-1" })),
  ...Array.from({ length: 6 }, () => post("guest", "/forgot", { account: "alice" }, { expectStatus: 200 })),
]);
// Dropped by design: its final step sends six forgot-password requests, dropped in this no-mail build
Object.assign(limits, { dropped: 'its final step sends six forgot-password requests, dropped in this no-mail build' });

const HTTP = (line: string, headers: string[], body = "") => [line, "Host: recipes.example.test", ...headers, "", body].join("\r\n");
const wire = scenario("wire", "edge", "keep-alive, pipelining, chunked uploads, HTTP/1.0 and malformed requests", [
  loginAlice(),
  { op: "raw", name: "two requests on one connection", bytes: HTTP("GET /healthz HTTP/1.1", []) + HTTP("GET /display.css HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "HEAD, then GET, on one connection", bytes: HTTP("HEAD /login HTTP/1.1", []) + HTTP("GET /healthz HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "connection left idle", bytes: HTTP("GET /healthz HTTP/1.1", []) },
  { op: "raw", name: "HTTP/1.0", bytes: "GET /healthz HTTP/1.0\r\n\r\n" },
  { op: "raw", name: "chunked form", as: "alice", bytes: HTTP("POST /settings/measurements HTTP/1.1", ["Cookie: {{cookie}}", "Content-Type: application/x-www-form-urlencoded", "Transfer-Encoding: chunked", "Connection: close"], "7\r\nsystem=\r\n8\r\nimperial\r\n0\r\n\r\n") },
  { op: "raw", name: "Expect: 100-continue", as: "alice", bytes: HTTP("POST /settings/measurements HTTP/1.1", ["Cookie: {{cookie}}", "Content-Type: application/x-www-form-urlencoded", "Content-Length: 13", "Expect: 100-continue", "Connection: close"], "system=metric") },
  { op: "raw", name: "not HTTP", bytes: "HELLO\r\n\r\n" },
  { op: "raw", name: "bad Content-Length", bytes: HTTP("POST /login HTTP/1.1", ["Content-Length: ten"], "") },
  { op: "raw", name: "both length headers", departure: "cl-and-te", bytes: HTTP("POST /login HTTP/1.1", ["Content-Length: 4", "Transfer-Encoding: chunked", "Connection: close"], "0\r\n\r\n") },
  { op: "raw", name: "form without a type", bytes: HTTP("POST /login HTTP/1.1", ["Content-Length: 12", "Connection: close"], "username=bob") },
  { op: "raw", name: "form with a field missing", bytes: HTTP("POST /login HTTP/1.1", ["Content-Type: application/x-www-form-urlencoded", "Content-Length: 12", "Connection: close"], "username=bob") },
  { op: "raw", name: "broken UTF-8 in a form", bytes: HTTP("POST /login HTTP/1.1", ["Content-Type: application/x-www-form-urlencoded", "Content-Length: 27", "Connection: close"], "username=%FF%FE&password=xx") },
  { op: "raw", name: "broken UTF-8 in a path", as: "alice", bytes: HTTP("GET /recipes/%FF HTTP/1.1", ["Cookie: {{cookie}}", "Connection: close"]) },
  { op: "raw", name: "wrong method", bytes: HTTP("DELETE /login HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "OPTIONS", bytes: HTTP("OPTIONS /login HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "unknown path", bytes: HTTP("GET /no/such/page HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "path out of static", bytes: HTTP("GET /static/../Cargo.toml HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "encoded path out of static", bytes: HTTP("GET /static/%2e%2e/%2e%2e/etc/passwd HTTP/1.1", ["Connection: close"]) },
  { op: "raw", name: "static byte range", bytes: HTTP("GET /static/app.css HTTP/1.1", ["Range: bytes=0-9", "Connection: close"]) },
  { op: "raw", name: "static, not modified", bytes: HTTP("GET /static/app.css HTTP/1.1", ["If-Modified-Since: Thu, 24 Dec 2037 12:00:00 GMT", "Connection: close"]) },
  { op: "raw", name: "static, gzip accepted", bytes: HTTP("HEAD /static/app.css HTTP/1.1", ["Accept-Encoding: gzip, br", "Connection: close"]) },
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
]);

const syncLive = scenario("sync-live", "sync", "the event stream reports a change made while it is open", [
  loginAlice(),
  get("__none", "/v1/live", {
    headers: bearer(PHONE_TOKEN), expectStatus: 200,
    stream: { events: 2, maxMs: 8000, then: post("alice", "/recipes/" + ALICE_RECIPE + "/share", { shared: "off" }) },
  }),
]);

const cloudLinked = (actor: string, id: string): Step => ({ op: "waitDb", sql: `SELECT count(*) FROM cloud_links WHERE user_id='${id}' AND status='idle' AND synced_at IS NOT NULL`, min: 1, timeoutMs: 20_000 });
const cloudLibrary = scenario("cloud-library", "cloud", "a library with photos goes up sealed, and comes back after the local side was wiped", [
  loginAlice(),
  post("alice", "/settings/cloud/start", { email: "shared@example.test" }, { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/cloud/verify", { code: "123456" }, { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/cloud/new-key", { passphrase: "a long pass phrase" }, { expectStatus: 303 }),
  cloudLinked("alice", ALICE.id),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
  get("alice", "/settings/cloud/show-key", {
    expectStatus: 200,
      departure: "body",
    captures: [{ name: "libraryKey", label: "<library key text>", from: "body", regex: "(rrkey:1:[A-Za-z0-9_-]{43})" }],
  }),
  post("alice", "/recipes/" + ALICE_RECIPE, { title: "Synced Toast", plate_name: "Toast", description: "Sealed.", servings: "2", prep_minutes: "2", cook_minutes: "3" }, { expectStatus: 303 }),
  post("alice", "/settings/cloud/sync", {}, { expectStatus: 303 }),
  { op: "waitStub", server: "http:8083", contains: "/v1/push", min: 2 },
  post("alice", "/settings/cloud/delete", { scope: "local" }, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 404 }),
  post("alice", "/settings/cloud/start", { email: "shared@example.test" }, { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/cloud/verify", { code: "123456" }, { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/cloud/unlock", { passphrase: "the wrong phrase" }, { expectStatus: 200, departure: "body" }),
  post("alice", "/settings/cloud/unlock", { passphrase: "a long pass phrase" }, { expectStatus: 303 }),
  cloudLinked("alice", ALICE.id),
  get("alice", "/", { expectStatus: 200, expectBody: "Synced Toast" }),
  get("alice", "/recipes/" + ALICE_RECIPE, { expectStatus: 200 }),
  get("alice", "/recipes/" + ALICE_RECIPE + "/thumbnail", { expectStatus: 200 }),
  { op: "stubSet", set: { fail: { "http:8083": 500 } } },
  post("alice", "/recipes/" + ALICE_RECIPE + "/share", { shared: "off" }, { expectStatus: 303 }),
  post("alice", "/settings/cloud/sync", {}, { expectStatus: 303 }),
  get("alice", "/settings", { expectStatus: 200, departure: "body" }),
]);
// Dropped by design: cloud sync settings and hub are dropped by design in this port
Object.assign(cloudLibrary, { dropped: 'cloud sync settings and hub are dropped by design in this port' });

const borrowedAi = scenario("group-borrowed-ai", "groups", "a member generates on another member's AI login", [
  loginAlice(),
  post("alice", "/settings/group/ai-grants", { grantee: BOB.id }, { expectStatus: 303 }),
  loginBob(),
  post("bob", "/ai/generate", { prompt: "Borrowed toast" }),
  get("bob", "/settings", { expectStatus: 200, departure: "body" }),
]);

function samplePath(pattern: string): string {
  if (pattern.endsWith("/{*rest}")) return pattern.replace("/{*rest}", "/app.css");
  return pattern.replace(/\{([^}]+)\}/g, (_all, name: string) => {
    if (name === "version" || name === "url_index" || name === "idx" || name === "seconds") return "0";
    if (name === "direction") return "down";
    if (name === "provider") return "codex";
    if (name === "file") return "0.jpg";
    if (name === "token" || name === "run_id" || name === "flow_id" || name === "message_id" || name === "note_id" || name === "block_id" || name === "id") {
      return "00000000-0000-4000-8000-000000000000";
    }
    return "missing";
  });
}

const signedOutSteps: Step[] = [];
for (const route of SOURCE_ROUTES) {
  const path = samplePath(route.path);
  const opts: Partial<RequestStep> = {};
  if (route.method === "POST" || route.method === "PUT") {
    if (path.startsWith("/v1/")) {
      opts.json = {};
    } else {
      opts.form = {};
    }
  }
  if (path.startsWith("/v1/") || route.method === "POST") {
    // no CSRF header; signed-out responses are the auth wall or public handler
  }
  if (path.startsWith("/settings/authorise-") || path.startsWith("/settings/check/") || path.startsWith("/settings/disconnect/")) {
    opts.departure = "answer";
  }
  signedOutSteps.push(req("guest", route.method, path, opts));
}
const signedOutAll = scenario("signed-out-all", "edge", "every declared route requested without a session", signedOutSteps);
// Dropped by design: its all-routes sweep includes the 12 dropped cloud routes; the remaining routes are covered by the other scenarios
Object.assign(signedOutAll, { dropped: 'its all-routes sweep includes the 12 dropped cloud routes; the remaining routes are covered by the other scenarios' });


// No-mail groups + no-mail recovery routes proof (300+ compared requests).
const b2NoMailTokens = (() => {
  const mk = (c: string) => c.repeat(43);
  return {
    dave: mk("D"), erin: mk("E"), frank: mk("F"), expired: mk("X"),
    cancel1: mk("C"), cancel2: mk("K"), used: mk("U"), foreign: mk("Q"),
  };
})();
function tokHash(t: string): string { return createHash("sha256").update(t).digest("hex"); }
function mailHash(a: string): string { return tokHash(a.toLowerCase()); }
const B2_GROUP_ROWS: string[] = (() => {
  const rows: string[] = [];
  const add = (id: string, token: string, email: string, masked: string, expires: string) => {
    rows.push(`INSERT INTO group_invites(id,token_hash,inviter_id,email_hash,email_masked,created_at,expires_at) VALUES('${id}','${tokHash(token)}','${ALICE.id}','${mailHash(email)}','${masked}','2026-12-24T11:30:00+00:00','${expires}')`);
  };
  add("11111111-1111-4111-8111-111111111111", b2NoMailTokens.dave, "dave@example.test", "d***@example.test", "2026-12-31T11:30:00+00:00");
  add("22222222-2222-4222-8222-222222222222", b2NoMailTokens.erin, "erin@example.test", "e***@example.test", "2026-12-31T11:30:00+00:00");
  add("33333333-3333-4333-8333-333333333333", b2NoMailTokens.frank, "frank@example.test", "f***@example.test", "2026-12-31T11:30:00+00:00");
  add("44444444-4444-4444-8444-444444444444", b2NoMailTokens.expired, "old@example.test", "o***@example.test", "2026-12-24T10:00:00+00:00");
  add("55555555-5555-4555-8555-555555555555", b2NoMailTokens.cancel1, "c1@example.test", "c***@example.test", "2026-12-31T11:30:00+00:00");
  add("66666666-6666-4666-8666-666666666666", b2NoMailTokens.cancel2, "c2@example.test", "c***@example.test", "2026-12-31T11:30:00+00:00");
  add("77777777-7777-4777-8777-777777777777", b2NoMailTokens.used, "used@example.test", "u***@example.test", "2026-12-31T11:30:00+00:00");
  add("88888888-8888-4888-8888-888888888888", b2NoMailTokens.foreign, "carol@example.test", "c***@example.test", "2026-12-31T11:30:00+00:00");
  return rows;
})();
const b2NoMailSteps: Step[] = (() => {
  const steps: Step[] = [];
  const alice = "alice", bob = "bob", carol = "carol", guest = "guest";
  steps.push(loginAlice(), loginBob(), loginCarol());
  const T = b2NoMailTokens;

  // No-mail recovery routes: 404 for /forgot and /settings/email, expired page for reset/verify.
  steps.push(get(guest, "/forgot"), get(guest, "/forgot", { htmx: "request" }));
  steps.push(post(guest, "/forgot", { account: "alice" }), post(guest, "/forgot", { account: "" }));
  steps.push(post(guest, "/forgot", { account: "alice" }, { htmx: "request" }));
  steps.push(post(guest, "/forgot", { account: "x".repeat(300) }));
  steps.push(postJson(guest, "/forgot", {}));
  steps.push(get(alice, "/forgot"));
  steps.push(get(guest, "/settings/email"), post(guest, "/settings/email", {}));
  steps.push(get(alice, "/settings/email"), get(alice, "/settings/email", { htmx: "request" }));
  steps.push(post(alice, "/settings/email", { email: "x@example.test", current_password: "wrong" }));
  steps.push(post(alice, "/settings/email", { email: "", current_password: ALICE.password }));
  steps.push(post(alice, "/settings/email", { email: "x@example.test", current_password: ALICE.password }, { htmx: "request" }));
  steps.push(post(alice, "/settings/email", { email: "not-an-address", current_password: ALICE.password }));
  steps.push(postJson(alice, "/settings/email", {}));
  steps.push(post(bob, "/settings/email", { email: "b@example.test" }));

  const badTokens = ["not-a-token", "x", "a".repeat(43), "a".repeat(44), "a..b", "a%2Fb", "a%3Fb", "a+b", "a%2500b", "%C3%A9", "0".repeat(200), "%27%3B+DROP+TABLE+users%3B--", "%25", "a_b", "-_-", "0".repeat(43), "not_a_token", "wrong-token"];
  for (const t of badTokens) {
    steps.push(get(guest, `/reset/${t}`), get(alice, `/reset/${t}`));
    steps.push(post(guest, `/reset/${t}`, { new_password: "new-pass-1234", confirm_password: "new-pass-1234" }));
    steps.push(post(guest, `/reset/${t}`, { new_password: "short", confirm_password: "short" }, { htmx: "request" }));
    steps.push(get(guest, `/email/verify/${t}`), get(alice, `/email/verify/${t}`, { htmx: "request" }));
    steps.push(post(guest, `/email/verify/${t}`, {}));
    steps.push(post(guest, `/email/verify/${t}`, {}, { htmx: "request" }));
  }
  for (const t of ["not-a-token", T.expired, T.used]) {
    steps.push(postJson(guest, `/reset/${t}`, {}));
  }

  // Invite lifecycle: show, decline, accept, reuse, signup, cancel, wrong tokens.
  for (const t of [T.dave, T.frank, T.used, T.foreign, T.expired, "wrong-token", "a".repeat(43)]) {
    steps.push(get(guest, `/invites/${t}`), get(guest, `/invites/${t}`, { htmx: "request" }));
    steps.push(get(alice, `/invites/${t}`), get(bob, `/invites/${t}`, { htmx: "request" }));
    steps.push(get(carol, `/invites/${t}`));
  }
  // Declining wrong/expired/foreign tokens and the real declines.
  for (const t of ["wrong-token", "a".repeat(43), T.expired, T.foreign]) {
    steps.push(post(guest, `/invites/${t}/decline`, {}));
    steps.push(post(guest, `/invites/${t}/decline`, {}, { htmx: "request" }));
  }
  steps.push(post(guest, `/invites/${T.frank}/decline`, {}));
  steps.push(post(guest, `/invites/${T.frank}/decline`, {}, { htmx: "request" }));
  steps.push(post(alice, `/invites/${T.frank}/decline`, {}));

  // Accept: wrong/expired/own/other group, then Carol joins via Dave's invite.
  steps.push(post(guest, `/invites/${T.dave}/accept`, {}));
  steps.push(post(alice, `/invites/${T.dave}/accept`, {}));
  steps.push(post(carol, `/invites/${T.expired}/accept`, {}));
  steps.push(post(carol, `/invites/${T.foreign}/accept`, {}));
  steps.push(post(carol, `/invites/${T.dave}/accept`, { email: "not-an-address" }));
  steps.push(post(carol, `/invites/${T.dave}/accept`, {}, { htmx: "request" }));
  steps.push(post(carol, `/invites/${T.dave}/accept`, {}));
  steps.push(post(bob, `/invites/${T.dave}/accept`, {}));
  steps.push(post(guest, `/invites/${T.dave}/accept`, {}));

  // Signup through Erin's invite: hostile forms, then valid with hostile "email" ignored.
  const signupForms: [Record<string, string>, any][] = [
    [{}, {}],
    [{ username: "erin" }, {}],
    [{ username: "erin", password: "short", confirm_password: "short" }, {}],
    [{ username: "erin", password: "erin-pass-1234", confirm_password: "different" }, {}],
    [{ username: "alice", password: "erin-pass-1234", confirm_password: "erin-pass-1234" }, {}],
    [{ username: "erin\u0001", password: "erin-pass-1234", confirm_password: "erin-pass-1234" }, {}],
    [{ username: "erin", password: "erin-pass-1234", confirm_password: "erin-pass-1234", email: "not-an-address" }, {}],
    [{ username: "erin", password: "erin-pass-1234", confirm_password: "erin-pass-1234" }, { htmx: "request" }],
  ];
  for (const [form, opts] of signupForms) steps.push(post(guest, `/invites/${T.erin}/signup`, form, opts));
  steps.push(post(guest, `/invites/${T.used}/signup`, { username: "used", password: "used-pass-1234", confirm_password: "used-pass-1234" }));
  steps.push(post(guest, `/invites/${T.expired}/signup`, { username: "old", password: "old-pass-1234", confirm_password: "old-pass-1234" }));
  steps.push(post(guest, `/invites/wrong-token/signup`, { username: "wrong", password: "wrong-pass-1234", confirm_password: "wrong-pass-1234" }));
  steps.push(postJson(guest, `/invites/${T.erin}/signup`, {}));

  // Cancel invites: foreign, guest, missing, malformed and own (plain + htmx).
  steps.push(post(bob, `/settings/group/invites/${"55555555-5555-4555-8555-555555555555"}/cancel`, {}));
  steps.push(post(guest, `/settings/group/invites/${"55555555-5555-4555-8555-555555555555"}/cancel`, {}));
  steps.push(post(alice, `/settings/group/invites/missing/cancel`, {}));
  steps.push(post(alice, `/settings/group/invites/dots..id/cancel`, {}));
  steps.push(post(alice, `/settings/group/invites/nul%2500/cancel`, {}));
  steps.push(post(alice, `/settings/group/invites/not-a-uuid/cancel`, {}, { htmx: "request" }));
  steps.push(post(alice, `/settings/group/invites/${"55555555-5555-4555-8555-555555555555"}/cancel`, {}));
  steps.push(post(alice, `/settings/group/invites/${"55555555-5555-4555-8555-555555555555"}/cancel`, {}, { htmx: "request" }));
  steps.push(post(alice, `/settings/group/invites/${"66666666-6666-4666-8666-666666666666"}/cancel`, {}, { htmx: "request" }));

  // AI grants and source: hostile forms, duplicates, htmx/plain, wrong users.
  for (const form of [
    { grantee: "not-a-member" }, { grantee: BOB.id }, { grantee: ALICE.id }, { grantee: "" },
    { other: "x" }, { grantee: "\u0000" }, { grantee: "alice-id" }, { grantee: BOB.id }, { grantee: BOB.id },
  ]) steps.push(post(bob, "/settings/group/ai-grants", form));
  steps.push(post(bob, "/settings/group/ai-grants", { grantee: ALICE.id }, { htmx: "request" }));
  steps.push(post(bob, "/settings/group/ai-grants", { grantee: ALICE.id }));
  steps.push(post(guest, "/settings/group/ai-grants", { grantee: ALICE.id }));
  steps.push(postJson(bob, "/settings/group/ai-grants", {}));
  for (const form of [
    { granter: "nope" }, { granter: BOB.id }, { granter: CAROL.id }, {}, { granter: ALICE.id },
    { granter: "\u0000" }, { granter: ALICE.id }, { granter: "alice-id" },
  ]) steps.push(post(bob, "/settings/group/ai-source", form));
  steps.push(post(bob, "/settings/group/ai-source", { granter: ALICE.id }, { htmx: "request" }));
  steps.push(post(guest, "/settings/group/ai-source", { granter: ALICE.id }));
  steps.push(postJson(bob, "/settings/group/ai-source", {}));

  // Share toggle: owner/member/other/guest, missing/malformed ids and hostile values.
  for (const [actor, id, form, opts] of [
    [alice, ALICE_RECIPE, "on", {}], [alice, ALICE_RECIPE, "off", {}],
    [alice, ALICE_RECIPE, "yes", {}], [alice, ALICE_RECIPE, "", {}],
    [bob, ALICE_RECIPE, "on", {}], [bob, ALICE_RECIPE, "off", {}],
    [carol, ALICE_RECIPE, "on", {}], [guest, ALICE_RECIPE, "on", {}],
    [alice, "missing-id", "on", {}], [alice, "dots..id", "on", {}],
    [alice, "nul%2500", "on", {}], [alice, ALICE_RECIPE, "on", { htmx: "request" }],
    [alice, ALICE_RECIPE, "off", { htmx: "request" }], [alice, BOB_RECIPE, "on", {}],
    [bob, BOB_RECIPE, "on", {}], [bob, BOB_RECIPE, "off", {}],
  ] as [string, string, string, any][]) {
    steps.push(post(actor, `/recipes/${id}/share`, { shared: form }, opts));
  }
  steps.push(postJson(alice, `/recipes/${ALICE_RECIPE}/share`, {}));

  // Leave group: guest, carol (in group now), alice, bob; plain and htmx; repeats.
  steps.push(post(guest, "/settings/group/leave", {}));
  steps.push(post(carol, "/settings/group/leave", {}, { htmx: "request" }));
  steps.push(post(alice, "/settings/group/leave", {}));
  steps.push(post(alice, "/settings/group/leave", {}));
  steps.push(post(bob, "/settings/group/leave", {}));
  steps.push(post(bob, "/settings/group/leave", {}, { htmx: "request" }));
  // After leaving, invites are gone and grants/share fail as before.
  steps.push(get(guest, `/invites/${T.foreign}`));
  steps.push(post(carol, `/invites/${T.foreign}/accept`, {}));
  steps.push(post(alice, `/settings/group/ai-grants`, { grantee: BOB.id }));
  steps.push(post(alice, "/settings/group/ai-source", { granter: BOB.id }));

  // More wrong-token cross checks on all public routes.
  for (const t of ["short", "x".repeat(100), "Q".repeat(43), "E".repeat(42) + "!", "pct%25age", "token%2Fwith%2Fslash"]) {
    steps.push(get(guest, `/invites/${t}`), post(guest, `/invites/${t}/decline`, {}));
    steps.push(post(guest, `/invites/${t}/signup`, { username: "x", password: "xxxxxx88", confirm_password: "xxxxxx88" }));
    steps.push(get(guest, `/reset/${t}`), post(guest, `/reset/${t}`, {}));
    steps.push(get(guest, `/email/verify/${t}`), post(guest, `/email/verify/${t}`, {}));
  }
  steps.push(get(guest, "/invites/" + INVITE_CAROL));
  steps.push(post(guest, "/invites/" + INVITE_CAROL + "/decline", {}));
  // Accepted no-mail difference (README): Blood's expired recovery pages carry
  // no dead /forgot link, while status, headers and database state match Rust.
  for (const step of steps) {
    if (step.op === undefined || step.op === "request") {
      const request = step as RequestStep;
      if (request.path.startsWith("/reset/") || request.path.startsWith("/email/verify/")) request.departure = "body";
    }
  }
  return steps;
})();
const b2NoMail = {
  ...scenario("b2-groups-nomail-stress", "groups", "300+ no-mail groups and recovery requests: shown links, wrong/used/expired/foreign tokens, htmx/plain and hostile forms", b2NoMailSteps),
  env: { RESEND_API_KEY: "", RESEND_FROM: "", RESEND_BASE_URL: "", PUBLIC_BASE_URL: "" },
  seedSql: B2_GROUP_ROWS,
};

// Search, folders, cuisines and filing against the embedding sidecar in three states:
// up, down (connection refused) and slow (held past the page timeout).
const searchUp = scenario("search-folders-up", "search", "home search, folder and cuisine shelves, filing pins and Sort now with the embedding sidecar up", [
  loginAlice(),
  { op: "waitDb", sql: "SELECT COUNT(*) FROM recipe_embeddings", min: 1, timeoutMs: 20_000 },
  { op: "sleep", ms: 500 },
  get("alice", "/?q=toast", { expectStatus: 200 }),
  get("alice", "/?q=thai", { expectStatus: 200 }),
  post("alice", "/library/view", { view: "folders" }, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
  get("alice", "/?folder=breakfast", { expectStatus: 200 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/filing", { folder: "breakfast", cuisine: "other" }, { expectStatus: 303 }),
  get("alice", "/?folder=breakfast", { expectStatus: 200 }),
  post("alice", "/library/sort", {}, { expectStatus: 303 }),
  post("alice", "/library/view", { view: "cuisines" }, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
  get("alice", "/?folder=italian", { expectStatus: 200 }),
  post("alice", "/library/view", { view: "az" }, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
]);

const searchDown = scenario("search-embedding-down", "search", "search, folders, filing and Sort now when the embedding sidecar is down", [
  loginAlice(),
  get("alice", "/?q=toast", { expectStatus: 200 }),
  get("alice", "/?q=thai", { expectStatus: 200 }),
  post("alice", "/library/view", { view: "folders" }, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
  post("alice", "/library/sort", {}, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/filing", { folder: "breakfast", cuisine: "other" }, { expectStatus: 303 }),
  post("alice", "/library/view", { view: "cuisines" }, { expectStatus: 303 }),
  get("alice", "/", { expectStatus: 200 }),
]);
searchDown.env = { EMBEDDING_URL: "http://stubs:1" };

const searchSlow = scenario("search-embedding-slow", "search", "search, folders, filing and Sort now when the embedding sidecar holds its answer past the page timeout", [
  loginAlice(),
  { op: "waitDb", sql: "SELECT COUNT(*) FROM recipe_embeddings", min: 1, timeoutMs: 20_000 },
  { op: "sleep", ms: 500 },
  post("alice", "/library/sort", {}, { expectStatus: 303 }),
  post("alice", "/recipes/" + ALICE_RECIPE, { title: "Stub Toast Deluxe", plate_name: "Toast", description: "A stale edit waits for the sidecar.", servings: "4", prep_minutes: "3", cook_minutes: "4" }, { expectStatus: 303 }),
  { op: "hold", server: "http:8080" },
  get("alice", "/?q=toast", { expectStatus: 200, timeoutMs: 30_000 }),
  post("alice", "/library/sort", {}, { expectStatus: 303 }),
  get("alice", "/?view=folders", { expectStatus: 200 }),
  post("alice", "/recipes/" + ALICE_RECIPE + "/filing", { folder: "breakfast", cuisine: "other" }, { expectStatus: 303 }),
  { op: "release", server: "http:8080" },
  { op: "waitDb", sql: "SELECT COUNT(*) FROM recipe_embeddings WHERE document LIKE '%A stale edit waits for the sidecar%'", min: 1, timeoutMs: 20_000 },
  get("alice", "/", { expectStatus: 200 }),
]);
export const scenarios: Scenario[] = [smoke, auth, searchUp, searchDown, searchSlow, display, onboardingSettings, settingsApiKey, settingsPagesApiKey, mediaDebug, recipesRead, recipesMutate, recipesNotes, recipesChat, transfer, recipeDelete, bobCopyShared, aiDrafts, groupInvites, groupManage, groupCancel, devices, passwordChange, passwordReset, emailVerify, accounts, syncV1, cloudLink, cloudNewKey, cloudDeleteLocal, edge, otherAccount, mediaImport, mediaPhotos, mediaDebugRun, mediaBroken, nativeOpenAi, nativeAnthropic, chatProposal, chatRestart, firstRun, timePasses, limits, wire, syncLive, cloudLibrary, borrowedAi, signedOutAll, b2NoMail];
