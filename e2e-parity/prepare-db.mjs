// Copy the parity seed database to a Blood-side database: apply the Rust
// migrations the Rust server would apply at startup (0033, 0034) and the
// portable trigger migration 0100, exactly as the parity harness does.
// usage: node prepare-db.mjs SEED OUT REPO_ROOT
import { copyFileSync, chmodSync, mkdirSync } from "node:fs";
import path from "node:path";
import { Migration33 } from "../blood/parity/allow.ts";

const [seed, out, repoRoot] = process.argv.slice(2);
if (!seed || !out || !repoRoot) {
  console.error("usage: prepare-db.mjs SEED OUT REPO_ROOT");
  process.exit(2);
}
mkdirSync(path.dirname(out), { recursive: true });
copyFileSync(seed, out);
chmodSync(out, 0o644);
const migration = path.join(repoRoot, "migrations/0100_portable_sync_triggers.sql");
new Migration33(migration, repoRoot).apply(out, "2026-12-24 11:59:00");
console.log(`prepared ${out}`);
