// Whole-database snapshots: every row, value type, schema object and header
// setting.
//
// The live file is never opened here. Blood's own SQLite must not share a file
// with C SQLite (docs/blood-plan.md), and a reader would hold locks the server
// can see. The database and its WAL are copied while nothing writes, and the
// copy is read.
import { DatabaseSync } from "node:sqlite";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import path from "node:path";

/** null, text, {int}, {real}, {blob} or {badText}: 1, 1.0, '1' and NULL all
 * stay different. */
export type DbCell = null | string | { int: string } | { real: string } | { blob: string } | { badText: string };
export interface DbRow {
  rowid: string;
  values: DbCell[];
}
export interface DbTable {
  name: string;
  columns: string[];
  rows: DbRow[];
}
export interface DbSnapshot {
  tables: DbTable[];
  /** "type name" -> SQL, for every table, index, trigger and view. */
  schema: Record<string, string>;
  pragmas: Record<string, string>;
}

export interface DbFiles {
  main: Buffer;
  wal: Buffer;
  journal: Buffer;
}

const empty = Buffer.alloc(0);
const read = (file: string) => (existsSync(file) ? readFileSync(file) : empty);
const stamp = (file: string) => {
  try {
    const stat = statSync(file, { bigint: true });
    return `${stat.size}:${stat.mtimeNs}:${stat.ino}`;
  } catch {
    return "-";
  }
};

/** The database files' bytes, read while no write landed in between. */
export async function readDbFiles(file: string): Promise<DbFiles> {
  const names = [file, `${file}-wal`, `${file}-journal`];
  for (let attempt = 0; attempt < 200; attempt += 1) {
    const before = names.map(stamp).join("|");
    const files = { main: read(names[0]), wal: read(names[1]), journal: read(names[2]) };
    if (names.map(stamp).join("|") === before) return files;
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  throw new Error(`${file} never stopped changing`);
}

export function sameFiles(a: DbFiles | undefined, b: DbFiles): boolean {
  return !!a && a.wal.equals(b.wal) && a.main.equals(b.main) && a.journal.equals(b.journal);
}

/** Writes copied files as a database another process can open. */
export function writeDbFiles(files: DbFiles, file: string) {
  mkdirSync(path.dirname(file), { recursive: true });
  for (const suffix of ["", "-wal", "-shm", "-journal"]) rmSync(`${file}${suffix}`, { force: true });
  writeFileSync(file, files.main);
  if (files.wal.length > 0) writeFileSync(`${file}-wal`, files.wal);
  if (files.journal.length > 0) writeFileSync(`${file}-journal`, files.journal);
}

/** Folds a copy's WAL into its main file, leaving one self-contained file. */
export function checkpointCopy(file: string) {
  const db = new DatabaseSync(file);
  try {
    db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
  } finally {
    db.close();
  }
}

const quote = (name: string) => `"${name.replaceAll('"', '""')}"`;

function cell(type: string, value: any): DbCell {
  if (type === "null") return null;
  if (type === "integer") return { int: String(value) };
  if (type === "real") return { real: Object.is(value, -0) ? "-0" : String(value) };
  const bytes = Buffer.from(value ?? []);
  if (type === "blob") return { blob: bytes.toString("base64") };
  const text = bytes.toString("utf8");
  return Buffer.from(text, "utf8").equals(bytes) ? text : { badText: bytes.toString("hex") };
}

/** Reads a database file that no server has open. */
export function readSnapshot(file: string, check = false): DbSnapshot {
  const db = new DatabaseSync(file);
  try {
    db.exec("PRAGMA query_only=ON; BEGIN");
    const all = (sql: string): any[] => {
      const statement = db.prepare(sql);
      statement.setReadBigInts(true);
      return statement.all() as any[];
    };
    const schema: Record<string, string> = {};
    for (const row of all("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name")) {
      schema[`${row.type} ${row.name}`] = `on ${row.tbl_name}: ${row.sql ?? "(automatic)"}`;
    }
    const pragmas: Record<string, string> = {};
    for (const name of ["user_version", "application_id", "encoding", "page_size", "auto_vacuum", "journal_mode"]) {
      pragmas[name] = String(Object.values(all(`PRAGMA ${name}`)[0] ?? {})[0]);
    }
    if (check) {
      pragmas.integrity_check = all("PRAGMA integrity_check").map((row) => row.integrity_check).join("; ");
      pragmas.foreign_key_check = JSON.stringify(all("PRAGMA foreign_key_check").map((row) => `${row.table}->${row.parent}`));
    }
    const tables: DbTable[] = [];
    const names = all("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").map((row) => row.name as string);
    for (const name of names) {
      const columns = all(`PRAGMA table_xinfo(${quote(name)})`).map((column) => column.name as string);
      // Text comes back as bytes, so an invalid sequence cannot be repaired
      // on the way in.
      const picks = columns.map((column, i) => {
        const c = quote(column);
        return `typeof(${c}) AS t${i}, CASE WHEN typeof(${c})='text' THEN CAST(${c} AS BLOB) ELSE ${c} END AS v${i}`;
      });
      const withoutRowid = /\bWITHOUT\s+ROWID\b/i.test(schema[`table ${name}`] ?? "");
      const rowid = withoutRowid ? "''" : "rowid";
      const rows = all(`SELECT ${rowid} AS r, ${picks.join(", ")} FROM ${quote(name)}${withoutRowid ? "" : " ORDER BY rowid"}`);
      tables.push({
        name,
        columns,
        rows: rows.map((row) => ({
          rowid: String(row.r),
          values: columns.map((_, i) => cell(row[`t${i}`], row[`v${i}`])),
        })),
      });
    }
    db.exec("COMMIT");
    return { tables, schema, pragmas };
  } finally {
    db.close();
  }
}

export function snapshotOf(files: DbFiles, scratch: string, check = false): DbSnapshot {
  writeDbFiles(files, scratch);
  return readSnapshot(scratch, check);
}

export function sha256Hex(value: string | Buffer): string {
  return createHash("sha256").update(value).digest("hex");
}

export const table = (snapshot: DbSnapshot, name: string) => snapshot.tables.find((t) => t.name === name);

/** Text of a cell, or undefined for another type. */
export const textOf = (value: DbCell | undefined) => (typeof value === "string" ? value : undefined);
