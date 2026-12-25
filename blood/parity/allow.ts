// The one intended schema difference: migration 0100, which rewrites the 21
// sync triggers for Blood's SQLite, queueing their writes in sync_docs through
// a job_doc_id column and two triggers. Nothing else is tolerated. The rule needs
// the migration file itself (--migration-0100) and checks both sides against
// their source: side A must still have the triggers of 0030, side B exactly
// those of the file.
import { createHash } from "node:crypto";
import { readFileSync, readdirSync } from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";
import type { MaskedSnapshot } from "./mask.ts";

const VERSION = "100";

/** The Rust app's own migrations, as sqlx records them. */
function rustMigrations(repoRoot: string) {
  const dir = path.join(repoRoot, "migrations");
  return readdirSync(dir).flatMap((name) => {
    const found = /^(\d+)_(.+)\.sql$/.exec(name);
    if (!found || Number(found[1]) >= Number(VERSION)) return [];
    const sql = readFileSync(path.join(dir, name), "utf8");
    return [{ version: Number(found[1]), description: found[2].replaceAll("_", " "), sql, checksum: createHash("sha384").update(sql).digest() }];
  }).sort((x, y) => x.version - y.version);
}

const strip = (sql: string) => sql.replace(/^\s*--.*$/gm, "").trim();

const COLUMN = "job_doc_id";
const ADD_COLUMN = /^ALTER\s+TABLE\s+sync_docs\s+ADD\s+COLUMN\s+job_doc_id\s+TEXT\s*;/i;
const DEVICE_COLUMN = /^ALTER\s+TABLE\s+sync_devices\s+ADD\s+COLUMN\s+ignored_recipes\s+INTEGER\s+NOT\s+NULL\s+DEFAULT\s+0\s*;/i;
const DEVICE_COLUMN_NAME = "ignored_recipes";
const QUEUE = ["sync_jobs_update", "sync_jobs_upsert"];
const RECORD = ["sync_record_account_delete", "sync_record_recipe_delete", "sync_record_version_delete", "sync_record_note_delete", "sync_record_chat_delete"];
const CHANGE = [
  "sync_record_recipe_photo", "sync_record_recipe_filing", "sync_record_note_photo",
  "sync_record_version_text", "sync_record_chat_text",
  "sync_record_recipe_step_delete", "sync_record_recipe_step_insert",
];
const RECORD_TABLE: Record<string, string> = {
  sync_record_account_delete: "users",
  sync_record_recipe_delete: "recipes",
  sync_record_version_delete: "recipe_versions",
  sync_record_note_delete: "recipe_notes",
  sync_record_chat_delete: "recipe_chat_messages",
  sync_record_recipe_photo: "recipes",
  sync_record_recipe_filing: "recipes",
  sync_record_note_photo: "recipe_notes",
  sync_record_version_text: "recipe_versions",
  sync_record_chat_text: "recipe_chat_messages",
  sync_record_recipe_step_delete: "recipe_blocks",
  sync_record_recipe_step_insert: "recipe_blocks",
};
const INDEX = /^CREATE\s+INDEX\s+sync_photo_index_doc\s+ON\s+sync_photo_index\(user_id,\s*kind,\s*doc_id\)\s*;/i;
const INDEX_YEAR = "sync_photo_index_doc";
const DELETIONS_TABLE = /^CREATE\s+TABLE\s+sync_deletions\s*\([^;]*\)\s*;/i;
const DELETIONS_NAME = "sync_deletions";
const CHANGES_TABLE = /^CREATE\s+TABLE\s+sync_changes\s*\([^;]*\)\s*;/i;
const CHANGES_NAME = "sync_changes";

/** The statements of the migration: the one column, triggers, photo index and deletion ledger. */
function triggerStatements(sql: string, file: string): { drops: string[]; creates: Map<string, string>; hasIndex: boolean; hasDeletions: boolean; hasChanges: boolean; hasDeviceColumn: boolean } {
  const drops: string[] = [];
  const creates = new Map<string, string>();
  let hasIndex = false;
  let hasDeletions = false;
  let hasChanges = false;
  let hasDeviceColumn = false;
  let rest = strip(sql);
  const column = ADD_COLUMN.exec(rest);
  if (!column) throw new Error(`${file}: expected to start by adding sync_docs.${COLUMN}`);
  rest = strip(rest.slice(column[0].length));
  const deviceColumn = DEVICE_COLUMN.exec(rest);
  if (deviceColumn) {
    hasDeviceColumn = true;
    rest = strip(rest.slice(deviceColumn[0].length));
  }
  while (rest) {
    const index = INDEX.exec(rest);
    if (index) { hasIndex = true; rest = strip(rest.slice(index[0].length)); continue; }
    const ledger = DELETIONS_TABLE.exec(rest);
    if (ledger) { hasDeletions = true; rest = strip(rest.slice(ledger[0].length)); continue; }
    const changes = CHANGES_TABLE.exec(rest);
    if (changes) { hasChanges = true; rest = strip(rest.slice(changes[0].length)); continue; }
    const drop = /^DROP\s+TRIGGER\s+(?:IF\s+EXISTS\s+)?(\w+)\s*;/i.exec(rest);
    const create = /^CREATE\s+TRIGGER\s+(\w+)\b[\s\S]*?\bEND\s*;/i.exec(rest);
    const match = drop ?? create;
    if (!match) throw new Error(`${file}: after the column only the photo index, deletion ledger, and DROP/CREATE TRIGGER are allowed, found: ${rest.slice(0, 80)}`);
    if (drop) drops.push(drop[1]);
    else creates.set(create![1], create![0].replace(/\s*;$/, ""));
    rest = strip(rest.slice(match[0].length));
  }
  return { drops, creates, hasIndex, hasDeletions, hasChanges, hasDeviceColumn };
}

export class Migration33 {
  file: string;
  sql: string;
  description: string;
  checksum: string;
  creates: Map<string, string>;
  original: Map<string, string>;
  hasIndex: boolean;
  hasDeletions: boolean;
  hasChanges: boolean;
  hasDeviceColumn: boolean;
  rust: ReturnType<typeof rustMigrations>;

  constructor(file: string, repoRoot: string) {
    this.file = file;
    this.sql = readFileSync(file, "utf8");
    const name = /^0*100_(.+)\.sql$/.exec(path.basename(file));
    if (!name) throw new Error(`${file}: expected a file named 0100_<description>.sql`);
    this.rust = rustMigrations(repoRoot);
    this.description = name[1].replaceAll("_", " ");
    this.checksum = createHash("sha384").update(this.sql).digest("base64");
    const { drops, creates, hasIndex, hasDeletions, hasChanges, hasDeviceColumn } = triggerStatements(this.sql, file);
    this.hasIndex = hasIndex;
    this.hasDeletions = hasDeletions;
    this.hasChanges = hasChanges;
    this.hasDeviceColumn = hasDeviceColumn;
    const source = readFileSync(path.join(repoRoot, "migrations", "0030_sync.sql"), "utf8");
    this.original = new Map([...source.matchAll(/^CREATE TRIGGER (\w+)\b[\s\S]*?^END;/gm)].map((m) => [m[1], m[0].replace(/;$/, "")]));
    const want = [...this.original.keys()].sort().join();
    const extras = [...QUEUE, ...(hasDeletions ? RECORD : []), ...(hasChanges ? CHANGE : [])].sort();
    const made = [...this.original.keys(), ...extras].sort().join();
    if (this.original.size !== 21 || [...drops].sort().join() !== want || [...creates.keys()].sort().join() !== made) {
      throw new Error(`${file}: must replace exactly the 21 triggers of 0030_sync.sql and add ${extras.join(", ")}`);
    }
    this.creates = creates;
  }

  /** Upgrades a stopped database copy: first what the Rust app applies at its
   * start, then ours, as before Blood takes over (docs/blood-plan.md). */
  apply(dbFile: string, now: string) {
    const db = new DatabaseSync(dbFile);
    try {
      const applied = db.prepare("SELECT 1 FROM _sqlx_migrations WHERE version = ?");
      if (applied.get(Number(VERSION))) return;
      const record = db.prepare("INSERT INTO _sqlx_migrations(version,description,installed_on,success,checksum,execution_time) VALUES(?,?,?,1,?,0)");
      db.exec("BEGIN");
      for (const m of this.rust) {
        if (applied.get(m.version)) continue;
        db.exec(m.sql);
        record.run(m.version, m.description, now, m.checksum);
      }
      db.exec(this.sql);
      record.run(Number(VERSION), this.description, now, Buffer.from(this.checksum, "base64"));
      db.exec("COMMIT");
      db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
    } finally {
      db.close();
    }
  }

  /** Copies of both snapshots with the intended difference taken out. What
   * does not match its source stays in and is reported. */
  reconcile(a: MaskedSnapshot, b: MaskedSnapshot): [MaskedSnapshot, MaskedSnapshot] {
    if (a.tables._sqlx_migrations?.rows.some((row) => row.version?.int === VERSION)) return [a, b];
    const schema = { ...b.schema };
    for (const [name, sql] of this.creates) {
      const key = `trigger ${name}`;
      const on = a.schema[key]?.split(": ")[0];
      if (a.schema[key] === `${on}: ${this.original.get(name)}` && b.schema[key] === `${on}: ${sql}`) schema[key] = a.schema[key];
    }
    for (const name of QUEUE) {
      const key = `trigger ${name}`;
      if (!(key in a.schema) && b.schema[key] === `on sync_docs: ${this.creates.get(name)}`) delete schema[key];
    }
    for (const name of [...RECORD, ...CHANGE]) {
      const key = `trigger ${name}`;
      const on = RECORD_TABLE[name];
      if (!(key in a.schema) && b.schema[key] === `on ${on}: ${this.creates.get(name)}`) delete schema[key];
    }
    const ledgerKey = `table ${DELETIONS_NAME}`;
    if (this.hasDeletions && !(ledgerKey in a.schema)) delete schema[ledgerKey];
    const changesKey = `table ${CHANGES_NAME}`;
    if (this.hasChanges && !(changesKey in a.schema)) delete schema[changesKey];
    const indexKey = `index ${INDEX_YEAR}`;
    if (this.hasIndex && !(indexKey in a.schema)) delete schema[indexKey];
    const table = "table sync_docs";
    if (b.schema[table]?.replace(`, ${COLUMN} TEXT`, "") === a.schema[table]) schema[table] = a.schema[table];
    const devicesSchema = "table sync_devices";
    if (this.hasDeviceColumn && b.schema[devicesSchema]?.replace(`, ${DEVICE_COLUMN_NAME} INTEGER NOT NULL DEFAULT 0`, "") === a.schema[devicesSchema]) schema[devicesSchema] = a.schema[devicesSchema];
    // A queued row never persists, so the column holds nothing afterwards.
    const tables = { ...b.tables };
    if (this.hasDeletions && !(DELETIONS_NAME in a.tables)) delete tables[DELETIONS_NAME];
    if (this.hasChanges && !(CHANGES_NAME in a.tables)) delete tables[CHANGES_NAME];
    const docs = tables.sync_docs;
    if (docs && !a.tables.sync_docs?.columns.includes(COLUMN) && docs.rows.every((row) => row[COLUMN] === null)) {
      tables.sync_docs = {
        columns: docs.columns.filter((column) => column !== COLUMN),
        rows: docs.rows.map(({ [COLUMN]: _, ...row }) => row),
      };
    }
    const devices = tables.sync_devices;
    if (this.hasDeviceColumn && devices && !a.tables.sync_devices?.columns.includes(DEVICE_COLUMN_NAME) && devices.rows.every((row) => row[DEVICE_COLUMN_NAME]?.int === "0")) {
      tables.sync_devices = {
        columns: devices.columns.filter((column) => column !== DEVICE_COLUMN_NAME),
        rows: devices.rows.map(({ [DEVICE_COLUMN_NAME]: _, ...row }) => row),
      };
    }
    const migrations = b.tables._sqlx_migrations;
    // Both apply the Rust migrations the seed lacks; only when they did differs.
    const theirs = new Map((a.tables._sqlx_migrations?.rows ?? []).map((row) => [row.version?.int, row]));
    const rows = migrations?.rows.map((row) => {
      const same = theirs.get(row.version?.int);
      return same && same.checksum?.blob === row.checksum?.blob ? { ...row, installed_on: same.installed_on } : row;
    }).filter((row) => !(
      row.version?.int === VERSION && row.description === this.description && row.success?.int === "1" &&
      row.checksum?.blob === this.checksum && /^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d$/.test(row.installed_on)
    ));
    if (migrations) tables._sqlx_migrations = { ...migrations, rows };
    return [a, { ...b, schema, tables }];
  }
}
