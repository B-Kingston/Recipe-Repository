// Planted differences, each a mistake a port could make. prove-plants.ts runs
// every one against its scenario and requires a report that names it.
import { createHash } from "node:crypto";
import { argon2id } from "./argon2.ts";
import { loadManifest } from "./lab.ts";
import type { Message, PlantRule } from "./plant-proxy.ts";

const M = loadManifest();
const R = M.recipes.alice.id as string;
const ALICE = M.users.alice.id as string;
const BOB = M.users.bob.id as string;
const BLOCKS = M.blocks.alice as { id: string; section: string; position: number }[];
const V = M.versions.alice as { id: string; version: number }[];
const N = M.notes.alice as { id: string; has_photo: number }[];

const header = (message: Message, name: string) => message.headers.find(([key]) => key.toLowerCase() === name)!;
const text = (change: (body: string) => string) => (message: Message) => {
  message.body = Buffer.from(change(message.body.toString("latin1")), "latin1");
};
const edited = "UPDATE recipes SET ";
const READ = { scenario: "recipes-read", on: new RegExp(`^GET /recipes/${R}$`) };
const EDIT = { scenario: "recipes-mutations", on: new RegExp(`^POST /recipes/${R}$`) };
const LOGIN = { scenario: "account-password", on: /^POST \/login$/ };
const CHANGED = { scenario: "account-password", on: /^POST \/settings\/password$/, nth: 3 };
const MAIL = { scenario: "account-email", on: /^POST \/settings\/email$/, nth: 3 };
const PHOTO = { scenario: "recipes-notes-photos", on: new RegExp(`^POST /recipes/${R}/thumbnail/upload$`) };
/** A valid hash of alice's new password with far weaker parameters: signing
 * in still works, so only the stored parameters give it away. */
const SALT = Buffer.from("0123456789abcdef");
const plain = (bytes: Buffer) => bytes.toString("base64").replace(/=+$/, "");
const WEAK = `$argon2id$v=19$m=8,t=1,p=1$${plain(SALT)}$${plain(argon2id(Buffer.from("alice-new-pass-5678"), SALT, 8, 1, 1, 32))}`;

export const plants: PlantRule[] = [
  // Ids and links between rows
  { id: "row-ids-swapped", what: "two recipes keep their rows but swap ids", ...EDIT, sql: [`UPDATE recipes SET id='tmp' WHERE id='${R}'`, `UPDATE recipes SET id='${R}' WHERE id='${M.recipes.bob.id}'`, `UPDATE recipes SET id='${M.recipes.bob.id}' WHERE id='tmp'`], expect: /table recipes/ },
  { id: "new-row-wrong-parent", what: "a new note is stored under another note's recipe", scenario: "recipes-notes-photos", on: /\/notes$/, sql: `UPDATE recipe_notes SET recipe_id='${M.recipes.bob.id}' WHERE rowid=(SELECT max(rowid) FROM recipe_notes)`, expect: /table recipe_notes[\s\S]*recipe_id/ },
  { id: "session-wrong-user", what: "the new session belongs to another account", ...LOGIN, sql: `UPDATE sessions SET user_id='${BOB}' WHERE rowid=(SELECT max(rowid) FROM sessions)`, expect: /table sessions[\s\S]*user_id/ },
  { id: "id-reused", what: "a deleted block's id is given to the block after it", scenario: "recipes-mutations", on: /\/blocks\/[^/]+\/delete$/, sql: `UPDATE recipe_blocks SET id='${BLOCKS[1].id}' WHERE id='${BLOCKS[3].id}'`, expect: /table recipe_blocks/ },
  { id: "form-posts-to-other-id", what: "one form on the page posts to another recipe", ...READ, answer: text((b) => b.replace(`/recipes/${R}/share`, `/recipes/${M.recipes.bob.id}/share`)), expect: /body: differs/ },
  { id: "redirect-to-other-new-id", what: "copying redirects to the original, not the copy", scenario: "bob-copy-shared", on: /\/copy$/, answer: (m) => { header(m, "location")[1] = `/recipes/${R}`; }, expect: /only B: location/i },
  // Values and types
  { id: "null-vs-empty", what: "a missing value stored as empty text", ...EDIT, sql: `UPDATE recipe_notes SET chat_message_id='' WHERE id='${N[1].id}'`, expect: /chat_message_id: A NULL\n.*B text ""/ },
  { id: "int-vs-real", what: "servings stored as 4.0 instead of 4", scenario: "recipes-mutations", on: EDIT.on, sql: ["PRAGMA writable_schema=ON", "UPDATE sqlite_master SET sql=replace(sql,'servings INTEGER','servings') WHERE name='recipes'", "PRAGMA writable_schema=RESET", `UPDATE recipes SET servings=4.0 WHERE id='${R}'`], expect: /servings: A integer 4\n.*B real 4/ },
  { id: "text-as-blob", what: "a text stored as a blob", ...LOGIN, sql: `UPDATE users SET created_at=CAST(created_at AS BLOB) WHERE id='${ALICE}'`, expect: /created_at: A text[\s\S]*B blob/ },
  { id: "hour-off", what: "updated_at an hour late", ...EDIT, sql: `${edited}updated_at='2026-12-24T13:00:00+00:00' WHERE id='${R}'`, expect: /updated_at/ },
  { id: "time-format-z", what: "Z instead of +00:00", ...EDIT, sql: `${edited}updated_at='2026-12-24T12:00:00Z' WHERE id='${R}'`, expect: /updated_at/ },
  { id: "time-format-fraction", what: "microseconds added to a timestamp", ...LOGIN, sql: "UPDATE sessions SET created_at='2026-12-24T12:00:00.000000+00:00' WHERE rowid=(SELECT max(rowid) FROM sessions)", expect: /created_at/ },
  { id: "session-too-long", what: "a session that lasts 31 days", ...LOGIN, sql: "UPDATE sessions SET expires_at='2027-01-24T12:00:00+00:00' WHERE rowid=(SELECT max(rowid) FROM sessions)", expect: /expires_at/ },
  { id: "one-seq-off", what: "one sync sequence number too high", ...EDIT, sql: `UPDATE sync_docs SET seq=seq+1 WHERE doc_id='${R}'`, expect: /table sync_docs[\s\S]*seq/ },
  { id: "sync-owner-wrong", what: "a sync document filed under another account", ...EDIT, sql: `UPDATE sync_docs SET user_id='${BOB}' WHERE doc_id='${V[0].id}'`, expect: /table sync_docs/ },
  { id: "photo-other-bytes", what: "one byte of the stored photo differs", ...PHOTO, sql: `${edited}thumbnail_jpeg=CAST(substr(thumbnail_jpeg,1,length(thumbnail_jpeg)-1)||x'00' AS BLOB) WHERE id='${R}'`, expect: /thumbnail_jpeg/ },
  { id: "trailing-space", what: "a stored text not trimmed", ...EDIT, sql: `${edited}title=title||' ' WHERE id='${R}'`, expect: /title/ },
  // Rows
  { id: "extra-row", what: "an extra version row", ...EDIT, sql: `INSERT INTO recipe_versions(id,recipe_id,version,snapshot,created_at) VALUES('44444444-4444-4444-8444-444444444444','${R}',77,'{}','2026-12-24T12:00:00+00:00')`, expect: /table recipe_versions: 4 rows in A, 5 in B/ },
  { id: "session-not-ended", what: "a password change leaves an old session alive", ...CHANGED, sql: `INSERT INTO sessions(token_hash,user_id,created_at,expires_at) VALUES('${"ab".repeat(32)}','${ALICE}','2026-12-24T11:00:00+00:00','2027-01-23T11:00:00+00:00')`, expect: /table sessions/ },
  { id: "reset-link-left", what: "a password change leaves the reset link", scenario: "account-reset", on: /^POST \/reset\//, nth: 3, sql: `INSERT INTO email_tokens(token_hash,user_id,purpose,email,created_at,expires_at) SELECT '${"cd".repeat(32)}','${ALICE}','reset','alice@example.test','2026-12-24T12:00:00+00:00','2026-12-24T13:00:00+00:00'`, expect: /table email_tokens/ },
  { id: "tombstone-missing", what: "a deleted recipe leaves no sync tombstone", scenario: "recipes-delete", on: /^POST .*\/delete$/, sql: `DELETE FROM sync_docs WHERE doc_id='${M.recipes.bob.id}'`, expect: /table sync_docs/ },
  { id: "index-row-missing", what: "the search index misses one recipe at start", scenario: "recipes-delete", on: /^POST \/login$/, sql: `DELETE FROM recipe_embeddings WHERE recipe_id='${R}'`, expect: /table recipe_embeddings/ },
  // Schema
  { id: "index-dropped", what: "an index is missing", ...EDIT, sql: "DROP INDEX sessions_user", expect: /only A has index sessions_user/ },
  { id: "trigger-dropped", what: "a sync trigger is missing", ...EDIT, sql: "DROP TRIGGER sync_recipes_insert", expect: /only A has trigger sync_recipes_insert/ },
  { id: "index-other-columns", what: "an index over other columns", ...EDIT, sql: ["DROP INDEX sessions_user", "CREATE INDEX sessions_user ON sessions(expires_at)"], expect: /index sessions_user/ },
  { id: "extra-table", what: "a table of its own", ...EDIT, sql: "CREATE TABLE blood_meta(a)", expect: /only B has table blood_meta/ },
  { id: "user-version", what: "PRAGMA user_version set", ...EDIT, sql: "PRAGMA user_version=33", expect: /user_version/ },
  { id: "migration-row", what: "another checksum in _sqlx_migrations", ...EDIT, sql: "UPDATE _sqlx_migrations SET checksum=x'00' WHERE version=30", expect: /table _sqlx_migrations/ },
  // Passwords and secrets
  { id: "weak-hash", what: "a password hash with weaker Argon2 parameters", ...CHANGED, sql: `UPDATE users SET password_hash='${WEAK}' WHERE id='${ALICE}'`, expect: /password hash \$argon2id\$v=19\$m=8,t=1/ },
  { id: "hash-of-other-password", what: "the hash does not belong to the new password", ...CHANGED, sql: `UPDATE users SET password_hash='$argon2id$v=19$m=19456,t=2,p=1$c29tZXNhbHRzb21lc2FsdA$QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVphYmNkZWY' WHERE id='${ALICE}'`, expect: /MATCHES NO PASSWORD/ },
  { id: "password-not-changed", what: "the old password stays", ...CHANGED, sql: `UPDATE users SET password_hash=(SELECT password_hash FROM users WHERE username='bob') WHERE id='${ALICE}'`, expect: /password hash of the fixture:bob/ },
  { id: "token-not-hashed", what: "the raw session token is stored", ...LOGIN, sql: "UPDATE sessions SET token_hash='c2Vzc2lvbi10b2tlbi1pbi10aGUtY2xlYXItMTIzNDU' WHERE rowid=(SELECT max(rowid) FROM sessions)", expect: /table sessions/ },
  { id: "log-leaks-token", what: "a device token in the server log", scenario: "sync-v1", on: /^GET \/v1\/account$/, nth: 2, log: `INFO auth token=${M.devices.phoneToken}\n`, expect: /log holds a secret: <token:alice phone>/ },
  { id: "log-leaks-password", what: "a password in the server log", ...LOGIN, log: `DEBUG form username=alice password=${M.users.alice.password}\n`, expect: /log holds a secret: a password/ },
  { id: "file-left", what: "a temporary file left in the data directory", scenario: "ai-drafts", on: /^POST \/ai\/generate$/, file: "kindle-recipes-auth-1.json", expect: /files in the data directory/ },
  // Outgoing requests
  { id: "mail-sent-twice", what: "the same mail sent twice", ...MAIL, stub: { server: "http:8082", repeat: true }, expect: /Resend mail stub: A sent 1, B sent 2/ },
  { id: "mail-not-sent", what: "a mail not sent", ...MAIL, stub: { server: "http:8082", remove: true }, expect: /Resend mail stub: A sent 1, B sent 0/ },
  { id: "stub-header-changed", what: "another key in the Authorization header", ...MAIL, stub: { server: "http:8082", header: ["authorization", "Bearer re_other"] }, expect: /only B: authorization/ },
  { id: "stub-header-missing", what: "no User-Agent on an outgoing request", ...MAIL, stub: { server: "http:8082", dropHeader: "user-agent" }, expect: /only A: user-agent/ },
  { id: "mail-to-other-address", what: "a mail to another address", ...MAIL, stub: { server: "http:8082", replace: ["new-alice@example.test", "new-alicf@example.test"] }, expect: /Resend mail stub[\s\S]*body/ },
  { id: "mail-link-other-host", what: "the mailed link uses another host", ...MAIL, stub: { server: "http:8082", replace: ["http://recipes.example.test/email", "http://recipes.example.tesz/email"] }, expect: /Resend mail stub[\s\S]*body/ },
  // Headers
  { id: "cookie-path", what: "a cookie path of /settings", ...LOGIN, answer: (m) => { const c = header(m, "set-cookie"); c[1] = c[1].replace("Path=/", "Path=/settings"); }, expect: /only B: set-cookie/ },
  { id: "second-cookie-dropped", what: "the second Set-Cookie is lost", scenario: "auth-login-logout", on: /^POST \/logout$/, answer: (m) => { const at = m.headers.map(([k]) => k.toLowerCase()).lastIndexOf("set-cookie"); m.headers.splice(at, 1); }, expect: /only A: set-cookie/ },
  { id: "header-order", what: "two headers in another order", ...READ, answer: (m) => { m.headers.push(m.headers.shift()!); }, expect: /same headers, other order/ },
  { id: "header-case", what: "Content-Type instead of content-type", ...READ, answer: (m) => { header(m, "content-type")[0] = "Content-Type"; }, expect: /only B: Content-Type/ },
  { id: "header-twice", what: "a header sent twice", ...READ, answer: (m) => { m.headers.push([...header(m, "content-type")]); }, expect: /headers/ },
  { id: "etag-of-other-bytes", what: "an ETag that does not belong to the photo", scenario: "recipes-read", on: new RegExp(`^GET /recipes/${R}/thumbnail$`), answer: (m) => { header(m, "etag")[1] = `"${createHash("sha256").update("x").digest("hex")}"`; }, expect: /only B: etag/ },
  { id: "reason-phrase", what: "303 Redirect instead of 303 See Other", ...LOGIN, answer: (m) => { m.statusLine = "HTTP/1.1 303 Redirect"; }, expect: /status: / },
  // Framing and bodies
  { id: "length-too-long", what: "Content-Length larger than the body", ...READ, bytes: (raw) => Buffer.from(raw.toString("latin1").replace(/content-length: (\d+)/i, (_a, n) => `content-length: ${Number(n) + 7}`), "latin1"), expect: /framing[\s\S]*Content-Length says/ },
  { id: "length-too-short", what: "Content-Length smaller than the body", ...READ, bytes: (raw) => Buffer.from(raw.toString("latin1").replace(/content-length: (\d+)/i, (_a, n) => `content-length: ${Number(n) - 7}`), "latin1"), expect: /framing[\s\S]*after the end/ },
  { id: "length-on-head", what: "HEAD with a wrong Content-Length", scenario: "recipes-read", on: new RegExp(`^HEAD /recipes/${R}$`), answer: (m) => { header(m, "content-length")[1] = "1"; }, expect: /content-length: 1\b/ },
  { id: "body-on-304", what: "a 304 with a body", scenario: "recipes-read", on: new RegExp(`^GET /recipes/${R}/thumbnail$`), nth: 2, answer: (m) => { m.body = Buffer.from("not empty"); }, expect: /framing[\s\S]*after the end/ },
  { id: "body-on-head", what: "HEAD answered with a body", scenario: "smoke-public", on: /^HEAD \/healthz$/, answer: (m) => { m.body = Buffer.from("ok"); }, expect: /framing/ },
  { id: "trailing-newline", what: "a newline after </html>", ...READ, answer: text((b) => `${b}\n`), expect: /body: differs/ },
  { id: "entity-style", what: "&quot; instead of &#34;", scenario: "recipes-read", on: /^GET \/$/, answer: text((b) => b.replace("&#38;", "&amp;").replace("&#x27;", "&#39;").replace("</title>", "&#x20;</title>")), expect: /body: differs/ },
  { id: "bad-utf8", what: "a broken UTF-8 byte in a page", ...READ, answer: (m) => { m.body = Buffer.concat([m.body.subarray(0, 900), Buffer.from([0xff]), m.body.subarray(901)]); }, expect: /body: differs/ },
  { id: "second-event-missing", what: "the change event never comes on the live stream", scenario: "sync-live", on: /^GET \/v1\/live$/, firstEventOnly: true, expect: /body: differs|framing/ },
  { id: "qr-other-code", what: "the pairing QR code holds another code than the page", scenario: "devices-pair-remove", on: /^POST \/settings\/devices\/pair$/, answer: text((b) => b.replace(/(<path d="M\d+ \d+h1v1h-1z)M(\d+) (\d+)h1v1h-1z/, "$1")), expect: /BROKEN/ },
];

/** Harmless relays: both must pass, or a "found" above proves nothing. */
export const controls: PlantRule[] = [
  { id: "control-relay", what: "nothing changed", scenario: "recipes-mutations", on: /^$/, expect: /^$/ },
  { id: "control-rewrite", what: "the answer parsed and written again unchanged", scenario: "account-password", on: /^POST \/login$/, answer: (m) => { m.headers = [...m.headers]; }, expect: /^$/ },
];
