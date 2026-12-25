// Checks of the harness's own parts that need no server:
//   node --test blood/parity/selftest.ts
import assert from "node:assert/strict";
import { test } from "node:test";
import { argon2id, verifyPhc } from "./argon2.ts";
import { readSnapshot, table } from "./db.ts";
import { assertAllowed, Refused } from "./docker-api.ts";
import { HERE, SEED_DB, loadManifest } from "./lab.ts";
import { Masker } from "./mask.ts";

const manifest = loadManifest();

test("Argon2id agrees with the reference vector and with the Rust server", () => {
  const hash = argon2id(Buffer.from("password"), Buffer.from("somesalt"), 256, 2, 1, 32);
  assert.equal(hash.toString("hex"), "9dfeb910e80bad0311fee20f9c0e2b12c17987b4cac90c2ef54d5b3021c68bfe");
  const users = table(readSnapshot(SEED_DB), "users")!;
  const stored = users.rows[0].values[users.columns.indexOf("password_hash")] as string;
  assert.equal(verifyPhc(stored, manifest.users.alice.password), true);
  assert.equal(verifyPhc(stored, "alice-pass-1235"), false);
});

const container = (change: object = {}, host: object = {}) => ({
  Image: "x", User: "1000:1000", ...change,
  HostConfig: { Binds: [`${HERE}/certs:/c:ro`], NetworkMode: "rr-parity-x-a", LogConfig: { Type: "none" }, ...host },
});

test("the Docker client refuses everything that is not the harness's own", () => {
  const create = "/containers/create?name=rr-parity-t";
  assertAllowed("POST", create, container());
  const refused: [string, string, unknown?][] = [
    ["POST", "/containers/recipe-repository-app-1/stop"],
    ["DELETE", "/containers/recipe-repository-app-1?force=true"],
    ["GET", "/containers/recipe-repository-app-1/json"],
    ["POST", "/containers/rr-parity-someone-else/stop"],
    ["POST", "/containers/rr-parity-t/exec", { Cmd: ["sh"] }],
    ["POST", "/containers/prune"],
    ["DELETE", "/volumes/recipe-data"],
    ["POST", "/networks/recipe-repository_default/connect", { Container: "x" }],
    ["DELETE", "/images/rr-parity-rust"],
    ["POST", "/images/create?fromImage=x"],
    ["POST", "/containers/create?name=other", container()],
    ["POST", create, container({ User: "0:0" })],
    ["POST", create, container({}, { Binds: ["/:/host"] })],
    ["POST", create, container({}, { Binds: ["/var/run/docker.sock:/s"] })],
    ["POST", create, container({}, { Binds: [`${HERE}/../../..:/x`] })],
    ["POST", create, container({}, { Privileged: true })],
    ["POST", create, container({}, { NetworkMode: "host" })],
    ["POST", create, container({}, { PortBindings: { "3000/tcp": [{ HostPort: "3000" }] } })],
    ["POST", create, container({}, { LogConfig: { Type: "json-file" } })],
    ["POST", create, container({}, { Binds: ["recipe-data:/data"] })],
  ];
  for (const [method, path, body] of refused) {
    assert.throws(() => assertAllowed(method, path, body), Refused, `${method} ${path} ${JSON.stringify(body ?? "")}`);
  }
});

test("random values are named by where they come from, never just hidden", () => {
  const seed = readSnapshot(SEED_DB);
  const masker = new Masker(manifest, seed);
  masker.registerSnapshot(seed);
  const [a, b] = [manifest.recipes.alice.id, manifest.recipes.bob.id].map((id: string) => masker.maskText(`/recipes/${id}`));
  assert.notEqual(a, b);
  assert.match(a, /recipes\.id#\d/);
  assert.notEqual(masker.maskText("a".repeat(43)), masker.maskText("b".repeat(43)));
  assert.match(masker.maskText(manifest.devices.phoneToken), /alice phone/);
});
