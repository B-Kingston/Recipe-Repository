// Planted differences for the proof script (and `--faults built-in`). Each
// targets one scenario so every change is reported separately.
import type { FaultRule } from "./fault-proxy.ts";

export function buildFaults(manifest: any): FaultRule[] {
  const aliceRecipe = manifest.recipes.alice.id as string;
  const bobRecipe = manifest.recipes.bob.id as string;
  const aliceId = manifest.users.alice.id as string;
  const bobId = manifest.users.bob.id as string;
  const noteText = manifest.notes.alice.find((n: any) => n.has_photo === 0).id as string;
  const currentRecipeBody = [
    "title=Stub+Toast+Deluxe",
    "plate_name=Toast",
    "description=Toasted+bread+with+butter+and+a+pinch+of+salt.",
    "servings=2",
    "prep_minutes=2",
    "cook_minutes=3",
  ].join("&");
  return [
    {
      id: "01-body-byte",
      description: "one character of the display CSS body changed",
      match: { scenario: "smoke-public", method: "GET", path: "^/display\\.css$", bodyIncludes: "" },
      response: { replaceBody: { from: "eink.css", to: "eink.csS" } },
    },
    {
      id: "02-cookie-httponly",
      description: "missing HttpOnly flag on the session cookie",
      match: { scenario: "auth-login-logout", method: "POST", path: "^/login$" },
      response: { removeCookieAttribute: { attribute: "HttpOnly" } },
    },
    {
      id: "03-swapped-attribute",
      description: "html lang attribute swapped from en to fr",
      match: { scenario: "recipes-read", method: "GET", path: `^/recipes/${aliceRecipe}$` },
      response: { replaceBody: { from: '<html lang="en">', to: '<html lang="fr">' } },
    },
    {
      id: "04-one-space",
      description: "one extra space in the settings page markup",
      match: { scenario: "display-settings", method: "GET", path: "^/settings/display$" },
      response: { replaceBody: { from: '<html lang="en">', to: '<html  lang="en">' } },
    },
    {
      id: "05-cookie-samesite",
      description: "missing SameSite=Lax on the sign-in cookie",
      match: { scenario: "onboarding-settings", method: "POST", path: "^/login$" },
      response: { removeCookieAttribute: { attribute: "SameSite" } },
    },
    {
      id: "06-dropped-header",
      description: "Content-Type response header dropped",
      match: { scenario: "media-debug-negative", method: "GET", path: "^/settings/media-debug$" },
      response: { dropHeader: ["content-type"] },
    },
    {
      id: "07-row-not-written",
      description: "recipe update request rewritten to unchanged values, so the row and version are never written",
      match: { scenario: "recipes-mutations", method: "POST", path: `^/recipes/${aliceRecipe}$` },
      request: { setBody: currentRecipeBody },
    },
    {
      id: "08-wrong-location",
      description: "thumbnail upload redirects to the wrong recipe URL",
      match: { scenario: "recipes-notes-photos", method: "POST", path: `/recipes/${aliceRecipe}/thumbnail/upload$` },
      response: { replaceHeader: { name: "location", from: "/recipes/", to: "/recipes/wrong" } },
    },
    {
      id: "09-dropped-location",
      description: "chat drawer redirect Location header dropped",
      match: { scenario: "recipes-chat", method: "POST", path: `/recipes/${aliceRecipe}/chat/drawer$` },
      response: { dropHeader: ["location"] },
    },
    {
      id: "10-added-header",
      description: "extra response header injected",
      match: { scenario: "library-transfer", method: "GET", path: "^/settings/library-data$" },
      response: { setHeader: { "x-parity-injected": "1" } },
    },
    {
      id: "11-body-byte",
      description: "one character of the delete confirmation page changed",
      match: { scenario: "recipes-delete", method: "GET", path: `^/recipes/${bobRecipe}/delete$` },
      response: { replaceBody: { from: "</html>", to: "</htmL>" } },
    },
    {
      id: "12-other-users-id",
      description: "another account's recipe id substituted into the shared page",
      match: { scenario: "bob-copy-shared", method: "GET", path: `^/recipes/${aliceRecipe}$` },
      response: { replaceBody: { from: aliceRecipe, to: bobRecipe, count: 1 } },
    },
    {
      id: "13-stub-request-only",
      description: "generation prompt altered so only the OpenAI stub request differs (same reply and rows)",
      match: { scenario: "ai-drafts", method: "POST", path: "^/ai/generate$" },
      request: { replaceBody: { from: "A%20fresh%20toast%20recipe", to: "A%20different%20toast%20recipe" } },
    },
    {
      id: "14-truncated-html",
      description: "invite page response missing its closing html tag",
      match: { scenario: "group-invites", method: "GET", path: "^/invites/[A-Za-z0-9_-]+$" },
      response: { removeBody: "</html>" },
    },
    {
      id: "15-wrong-status-leave",
      description: "group leave answers 302 instead of 303",
      match: { scenario: "group-manage", method: "POST", path: "^/settings/group/leave$" },
      response: { status: 302 },
    },
    {
      id: "16-wrong-status-cancel",
      description: "invite cancel answers 200 instead of 303",
      match: { scenario: "group-cancel-invite", method: "POST", path: "^/settings/group/invites/[^/]+/cancel$" },
      response: { status: 200 },
    },
    {
      id: "17-reordered-list",
      description: "two device list rows reordered in the Settings page",
      match: { scenario: "devices-pair-remove", method: "GET", path: "^/settings$" },
      response: { swapRegex: { pattern: '<li class="device-row">[\\s\\S]*?</li>', indexA: 0, indexB: 1 } },
    },
    {
      id: "18-cookie-max-age",
      description: "Max-Age missing from the rotated session cookie",
      match: { scenario: "account-password", method: "POST", path: "^/settings/password$" },
      response: { removeCookieAttribute: { attribute: "Max-Age" } },
    },
    {
      id: "19-dropped-set-cookie",
      description: "all Set-Cookie headers dropped from the password reset response",
      match: { scenario: "account-reset", method: "POST", path: "^/reset/" },
      response: { dropHeader: ["set-cookie"] },
    },
    {
      id: "20-body-form-action",
      description: "email form action changed in the response body",
      match: { scenario: "account-email", method: "GET", path: "^/settings/email$" },
      response: { replaceBody: { from: 'action="/settings/email"', to: 'action="/settings/emial"' } },
    },
    {
      id: "21-wrong-account-switch",
      description: "account switch request changed to another account's user id",
      match: { scenario: "accounts-new-switch-delete", method: "POST", path: "^/accounts/switch$" },
      request: { replaceBody: { from: `user_id=${aliceId}`, to: `user_id=${bobId}` } },
    },
    {
      id: "22-json-field-changed",
      description: "v1 account hasPassphrase field changed in the JSON body",
      match: { scenario: "sync-v1", method: "GET", path: "^/v1/account$" },
      response: { replaceBody: { from: '"hasPassphrase":true', to: '"hasPassphrase":false' } },
    },
    {
      id: "23-wrong-key-text",
      description: "cloud show-key text changed rrkey:1 to rrkey:2",
      match: { scenario: "cloud-link-key-sync-unlink", method: "GET", path: "^/settings/cloud/show-key$", occurrence: 2 },
      response: { replaceBody: { from: "rrkey:1:", to: "rrkey:2:" } },
    },
    {
      id: "24-wrong-content-type",
      description: "Settings page Content-Type changed to text/plain",
      match: { scenario: "cloud-new-key-delete", method: "GET", path: "^/settings$" },
      response: { setHeader: { "content-type": "text/plain" } },
    },
    {
      id: "25-appended-body",
      description: "extra comment appended to the Settings page",
      match: { scenario: "cloud-delete-local", method: "GET", path: "^/settings$" },
      response: { appendBody: "<!--injected-->" },
    },
    {
      id: "26-dropped-htmx-header",
      description: "htmx error retarget header dropped",
      match: { scenario: "edge-htmx-origin-head", method: "POST", path: "^/settings/display$" },
      response: { dropHeader: ["hx-retarget"] },
    },
  ];
}
