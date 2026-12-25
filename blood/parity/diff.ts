// Readable differences. Everything here is about telling a porting agent
// which side holds what, where, without making them open the raw files.
import { createHash } from "node:crypto";
import type { MaskedSnapshot } from "./mask.ts";

const ENTITY_RE = /^&(?:#\d+|#x[0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*);/;
const KNOWN_ENTITY: Record<string, string> = {
  "&amp;": "&amp;", "&#38;": "&amp;",
  "&lt;": "&lt;", "&#60;": "&lt;",
  "&gt;": "&gt;", "&#62;": "&gt;",
  "&quot;": "&quot;", "&#34;": "&quot;",
  "&#39;": "&#39;", "&apos;": "&#39;",
};

/** Browser-equivalent HTML canonical form for comparison: named vs decimal
 * entities, raw NUL vs U+FFFD, and a raw `&` that is not an entity reference. */
export function normalizeHtml(s: string): string {
  let out = "";
  for (let i = 0; i < s.length; ) {
    const ch = s[i]!;
    if (ch === "\0") {
      out += "\uFFFD";
      i += 1;
    } else if (ch === "&") {
      const m = ENTITY_RE.exec(s.slice(i));
      if (m) {
        out += KNOWN_ENTITY[m[0]] ?? m[0];
        i += m[0].length;
      } else {
        out += "&amp;";
        i += 1;
      }
    } else {
      out += ch;
      i += 1;
    }
  }
  return out;
}

export const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

export function clip(text: string, max = 240): string {
  const visible = text.replace(/\\/g, "\\\\").replace(/\r/g, "\\r").replace(/\n/g, "\\n").replace(/\t/g, "\\t");
  return visible.length > max ? `${visible.slice(0, max)}… (${text.length} characters)` : visible;
}

/** The first place two texts differ, and how many lines do. */
export function textDiff(label: string, a: string, b: string): string {
  let at = 0;
  while (at < a.length && at < b.length && a[at] === b[at]) at += 1;
  let end = 0;
  while (end < a.length - at && end < b.length - at && a[a.length - 1 - end] === b[b.length - 1 - end]) end += 1;
  const line = a.slice(0, at).split("\n").length;
  const part = (text: string) => {
    const from = Math.max(0, at - 60);
    const stop = text.length - end;
    const middle = clip(text.slice(at, stop), 300);
    return `${clip(text.slice(from, at), 200)}⟦${middle}⟧${clip(text.slice(stop, stop + 40), 80)}`;
  };
  const out = [`${label}: differs at line ${line}, character ${at} (A has ${a.length} characters, B ${b.length}); ⟦⟧ marks the change`, `  A: ${part(a)}`, `  B: ${part(b)}`];
  const [linesA, linesB] = [a.split("\n"), b.split("\n")];
  if (linesA.length > 1 || linesB.length > 1) {
    const count = (from: string[], other: string[]) => {
      const left = new Map<string, number>();
      for (const l of other) left.set(l, (left.get(l) ?? 0) + 1);
      return from.filter((l) => {
        const n = left.get(l) ?? 0;
        if (n > 0) left.set(l, n - 1);
        return n === 0;
      });
    };
    const [onlyA, onlyB] = [count(linesA, linesB), count(linesB, linesA)];
    if (onlyA.length + onlyB.length === 0) out.push("  the same lines in another order");
    else if (onlyA.length > 1 || onlyB.length > 1) {
      out.push(`  lines only in A (${onlyA.length}):`, ...onlyA.slice(0, 5).map((l) => `    - ${clip(l.trim(), 200)}`));
      out.push(`  lines only in B (${onlyB.length}):`, ...onlyB.slice(0, 5).map((l) => `    + ${clip(l.trim(), 200)}`));
    }
  }
  return out.join("\n");
}

export function headerDiff(a: [string, string][], b: [string, string][]): string[] {
  const text = ([name, value]: [string, string]) => `${name}: ${value}`;
  const [left, right] = [a.map(text), b.map(text)];
  const rest = [...right];
  const onlyA = left.filter((line) => {
    const i = rest.indexOf(line);
    if (i >= 0) rest.splice(i, 1);
    return i < 0;
  });
  if (onlyA.length + rest.length === 0) {
    return [`headers: same headers, other order\n  A: ${a.map(([n]) => n).join(", ")}\n  B: ${b.map(([n]) => n).join(", ")}`];
  }
  return ["headers:", ...onlyA.map((l) => `  only A: ${clip(l, 400)}`), ...rest.map((l) => `  only B: ${clip(l, 400)}`)];
}

function cellText(value: any): string {
  if (value === undefined) return "(no such column)";
  if (value === null) return "NULL";
  if (typeof value === "string") return `text ${JSON.stringify(clip(value, 300))}`;
  if ("int" in value) return `integer ${value.int}`;
  if ("real" in value) return `real ${value.real}`;
  if ("blob" in value) {
    const bytes = Buffer.from(value.blob, "base64");
    return `blob of ${bytes.length} bytes, sha256 ${createHash("sha256").update(bytes).digest("hex").slice(0, 16)}`;
  }
  return JSON.stringify(value);
}

function rowName(row: Record<string, any>, columns: string[]): string {
  const keys = columns.filter((c) => /^(id|.*_id|idx|version|seconds|username|key|name|position)$/.test(c)).slice(0, 4);
  return (keys.length > 0 ? keys : columns.slice(0, 2)).map((c) => `${c}=${clip(typeof row[c] === "string" ? row[c] : cellText(row[c]), 70)}`).join(", ");
}

export function dbDiff(a: MaskedSnapshot, b: MaskedSnapshot): string[] {
  const out: string[] = [];
  for (const [kind, left, right] of [["setting", a.pragmas, b.pragmas], ["schema", a.schema, b.schema]] as const) {
    for (const key of [...new Set([...Object.keys(left), ...Object.keys(right)])].sort()) {
      if (left[key] === right[key]) continue;
      if (left[key] === undefined) out.push(`database ${kind}: only B has ${key}: ${clip(right[key], 300)}`);
      else if (right[key] === undefined) out.push(`database ${kind}: only A has ${key}: ${clip(left[key], 300)}`);
      else out.push(textDiff(`database ${kind} ${key}`, left[key], right[key]));
    }
  }
  for (const name of [...new Set([...Object.keys(a.tables), ...Object.keys(b.tables)])].sort()) {
    const [ta, tb] = [a.tables[name], b.tables[name]];
    if (!ta || !tb || same(ta, tb)) continue;
    if (!same(ta.columns, tb.columns)) {
      out.push(`table ${name}: columns A=${ta.columns.join(",")} B=${tb.columns.join(",")}`);
      continue;
    }
    const keyOf = (row: any) => JSON.stringify(row);
    const inB = new Set(tb.rows.map(keyOf));
    const inA = new Set(ta.rows.map(keyOf));
    const onlyA = ta.rows.filter((row) => !inB.has(keyOf(row)));
    const onlyB = tb.rows.filter((row) => !inA.has(keyOf(row)));
    if (onlyA.length + onlyB.length === 0) {
      out.push(`table ${name}: the same rows, but in another order or repeated (A ${ta.rows.length}, B ${tb.rows.length})`);
      continue;
    }
    out.push(`table ${name}: ${ta.rows.length} rows in A, ${tb.rows.length} in B`);
    const left = [...onlyB];
    for (const row of onlyA.slice(0, 4)) {
      // The row of B with the most equal cells is the same row, changed.
      let best = -1;
      let score = 0;
      left.forEach((other, i) => {
        const equal = ta.columns.filter((c) => same(row[c], other[c])).length;
        if (equal > score) [best, score] = [i, equal];
      });
      if (best < 0 || score * 2 < ta.columns.length) {
        out.push(`  only A has the row ${rowName(row, ta.columns)}`);
        continue;
      }
      const other = left.splice(best, 1)[0];
      out.push(`  row ${rowName(row, ta.columns)}`);
      for (const c of ["(rowid)", ...ta.columns]) {
        if (same(row[c], other[c])) continue;
        if (typeof row[c] === "string" && typeof other[c] === "string" && row[c].length + other[c].length > 300) out.push(textDiff(`    ${c}`, row[c], other[c]));
        else out.push(`    ${c}: A ${c === "(rowid)" ? row[c] : cellText(row[c])}`, `    ${" ".repeat(c.length)}  B ${c === "(rowid)" ? other[c] : cellText(other[c])}`);
      }
    }
    for (const row of left.slice(0, 4)) out.push(`  only B has the row ${rowName(row, ta.columns)}`);
    if (onlyA.length > 4 || left.length > 4) out.push(`  … ${onlyA.length} rows differ in A, ${onlyB.length} in B`);
  }
  return out;
}

export interface StubEntry {
  server: string;
  method: string;
  url: string;
  headers: [string, string][];
  body: string;
}

const STUB_NAMES: Record<string, string> = {
  "http:8080": "embeddings",
  "http:8081": "AI endpoint",
  "http:8082": "Resend mail",
  "http:8083": "cloud hub",
  "https:443": "TLS host",
};

export function stubDiff(a: StubEntry[], b: StubEntry[]): string[] {
  const out: string[] = [];
  for (const server of [...new Set([...a, ...b].map((e) => e.server))].sort()) {
    const [left, right] = [a.filter((e) => e.server === server), b.filter((e) => e.server === server)];
    if (same(left, right)) continue;
    const name = `requests to the ${STUB_NAMES[server] ?? server} stub`;
    if (left.length !== right.length) {
      const list = (entries: StubEntry[]) => entries.map((e) => `${e.method} ${clip(e.url, 80)}`).join(", ") || "(none)";
      out.push(`${name}: A sent ${left.length}, B sent ${right.length}\n  A: ${clip(list(left), 700)}\n  B: ${clip(list(right), 700)}`);
      continue;
    }
    const i = left.findIndex((entry, k) => !same(entry, right[k]));
    const [x, y] = [left[i], right[i]];
    out.push(`${name}, number ${i + 1} since the last step (${x.method} ${clip(x.url, 100)}):`);
    if (x.method !== y.method || x.url !== y.url) out.push(`  A: ${x.method} ${x.url}`, `  B: ${y.method} ${y.url}`);
    if (!same(x.headers, y.headers)) out.push(...headerDiff(x.headers, y.headers).map((l) => `  ${l}`));
    if (x.body !== y.body) out.push(textDiff("  body", x.body, y.body));
  }
  return out;
}

export const indent = (text: string, prefix: string) => text.split("\n").map((line) => prefix + line).join("\n");
