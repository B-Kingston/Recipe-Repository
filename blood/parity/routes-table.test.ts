// Route-table comparison test: keeps blood/ROUTES.md, the Blood route
// registrations and the Rust source oracle in lockstep.
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { parseSourceRoutes, type RouteDef } from "./routes-src.ts";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, "../..");
const BLOOD_ROOT = path.join(REPO_ROOT, "blood");

type Keyed = { method: string; path: string; key: string };

function key(method: string, routePath: string): string {
  return `${method} ${routePath}`;
}

function sorted(keys: Iterable<string>): string[] {
  return [...keys].sort();
}

function parseMarkdownTable(section: string): Set<string> {
  const out = new Set<string>();
  for (const line of section.split("\n")) {
    const match = /^\|\s*(GET|POST|PUT|DELETE|HEAD|PATCH|OPTIONS)\s*\|\s*`([^`]+)`\s*\|/.exec(line.trim());
    if (match) out.add(key(match[1], match[2]));
  }
  return out;
}

function parseRoutesMarkdown(text: string): { wired: Set<string>; pending: Set<string>; dropped: Set<string> } {
  const start = text.indexOf("## Wired routes");
  const pendingAt = text.indexOf("## Pending sync API routes");
  const droppedAt = text.indexOf("## Dropped by design");
  assert.ok(start >= 0 && droppedAt > start, "ROUTES.md has the wired and dropped route sections");
  const wiredEnd = pendingAt > start && pendingAt < droppedAt ? pendingAt : droppedAt;
  return {
    wired: parseMarkdownTable(text.slice(start, wiredEnd)),
    pending: pendingAt >= 0 && pendingAt < droppedAt ? parseMarkdownTable(text.slice(pendingAt, droppedAt)) : new Set<string>(),
    dropped: parseMarkdownTable(text.slice(droppedAt)),
  };
}

function bloodRouteRegistrations(): { keys: Set<string>; duplicates: string[] } {
  const keys = new Set<string>();
  const duplicates: string[] = [];
  const pkgRoot = path.join(BLOOD_ROOT, "pkg");
  const methods: Record<string, string> = {
    Get: "GET", Post: "POST", Put: "PUT", Delete: "DELETE", Head: "HEAD", Patch: "PATCH", Options: "OPTIONS",
  };
  const add = (method: string, routePath: string) => {
    const k = key(method, routePath);
    if (keys.has(k)) duplicates.push(k);
    keys.add(k);
  };
  for (const dir of readdirSync(pkgRoot, { withFileTypes: true })) {
    if (!dir.isDirectory() || dir.name === "server_demo") continue;
    const dirPath = path.join(pkgRoot, dir.name);
    for (const name of readdirSync(dirPath)) {
      if (!name.endsWith(".blood") || name.includes("test")) continue;
      const source = readFileSync(path.join(dirPath, name), "utf8");
      for (const line of source.split("\n")) {
        const trimmed = line.trim();
        if (trimmed.startsWith("//")) continue;
        for (const match of line.matchAll(/web\.route\(\s*mut\s+\w+\s*,\s*\.(\w+)\s*,\s*"([^"]+)"/g)) {
          const method = methods[match[1]];
          assert.ok(method, `known method .${match[1]} in ${name}`);
          add(method, match[2]);
        }
        for (const match of line.matchAll(/web\.fast_get\(\s*mut\s+\w+\s*,\s*"([^"]+)"/g)) {
          add("GET", match[1]);
        }
        for (const match of line.matchAll(/web\.route_lenient_form\(\s*mut\s+\w+\s*,\s*\.(\w+)\s*,\s*"([^"]+)"/g)) {
          const method = methods[match[1]];
          assert.ok(method, `known method .${match[1]} in ${name}`);
          add(method, match[2]);
        }
      }
    }
  }
  return { keys, duplicates };
}

const DROPPED_PREFIXES = [
  "/settings/cloud/",
  "/settings/authorise-",
  "/settings/check/",
  "/settings/disconnect/",
];

function isSyncRoute(route: Keyed): boolean {
  return route.path.startsWith("/v1/") || route.path.startsWith("/settings/devices/");
}

function isDroppedRoute(route: Keyed): boolean {
  return DROPPED_PREFIXES.some((prefix) => route.path.startsWith(prefix));
}

test("ROUTES.md, Blood registrations and Rust source agree", () => {
  const source: RouteDef[] = parseSourceRoutes(REPO_ROOT);
  const docText = readFileSync(path.join(BLOOD_ROOT, "ROUTES.md"), "utf8");
  const doc = parseRoutesMarkdown(docText);
  const blood = bloodRouteRegistrations();

  assert.deepEqual(blood.duplicates, [], "no duplicate Blood route registrations");

  const sourceKeys = new Set(source.map((route) => route.key));
  assert.equal(sourceKeys.size, 146, "Rust source route count");
  assert.equal(doc.wired.size, 130, "ROUTES.md wired registration count");
  assert.equal(doc.pending.size, 0, "ROUTES.md pending route count");
  assert.equal(doc.dropped.size, 19, "ROUTES.md dropped route count");
  assert.equal(blood.keys.size, 130, "Blood source registration count");

  // Every Blood registration is in ROUTES.md's wired table and vice versa.
  assert.deepEqual(sorted(blood.keys), sorted(doc.wired));

  // The two Blood static routes replace Rust's one /static/{*rest} mount,
  // and Blood's explicit HEAD on blobs matches Axum's implicit HEAD for GET.
  const wiredAsSource = new Set(doc.wired);
  assert.ok(wiredAsSource.delete(key("GET", "/static")));
  assert.ok(wiredAsSource.delete(key("GET", "/static/*path")));
  wiredAsSource.add(key("GET", "/static/{*rest}"));
  assert.ok(wiredAsSource.delete(key("HEAD", "/v1/blobs/{id}")));
  assert.ok(wiredAsSource.delete(key("GET", "/healthz/backup")));
  assert.equal(wiredAsSource.size, 127);

  // Source routes split exactly into wired and dropped cloud/subscription.
  const droppedSource = new Set<string>();
  for (const route of source) {
    if (isDroppedRoute(route)) droppedSource.add(route.key);
  }
  assert.deepEqual(sorted(doc.dropped), sorted(droppedSource));
  assert.equal(doc.pending.size, 0, "no pending source routes remain");

  const covered = new Set([...wiredAsSource, ...droppedSource]);
  assert.deepEqual(sorted(covered), sorted(sourceKeys), "every Rust source route is classified exactly once");
});
