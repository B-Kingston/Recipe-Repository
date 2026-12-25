// Summarise results/<suite>/results.json into results/SUMMARY.md and print
// a compact count table.
import fs from "node:fs";
import path from "node:path";
import { OUT } from "./common.mjs";

const suites = fs.existsSync(OUT)
  ? fs.readdirSync(OUT).filter((name) => fs.existsSync(path.join(OUT, name, "results.json"))).sort()
  : [];
const lines = ["# Browser parity summary", "", "| Suite | Checks | Differences |", "|---|---:|---:|"];
const failed = [];
let totalChecks = 0;
let totalDiff = 0;
for (const suite of suites) {
  const data = JSON.parse(fs.readFileSync(path.join(OUT, suite, "results.json"), "utf8"));
  const checks = data.entries.filter((e) => e.type !== "axe");
  const diffs = checks.filter((e) => e.equal === false);
  totalChecks += checks.length;
  totalDiff += diffs.length;
  lines.push(`| ${suite} | ${checks.length} | ${diffs.length} |`);
  for (const d of diffs) failed.push({ suite, name: d.name, variant: d.variant || "", detail: (d.detail || "").slice(0, 400) });
}
lines.push("", `**Total:** ${totalChecks} checks, ${totalDiff} differences.`, "");
if (failed.length) {
  lines.push("## Differences", "");
  for (const d of failed) lines.push(`- **${d.suite}** ${d.name}${d.variant ? " (" + d.variant + ")" : ""}: ${d.detail}`);
  lines.push("");
}
fs.writeFileSync(path.join(OUT, "SUMMARY.md"), lines.join("\n"));
console.log(lines.slice(0, 2 + suites.length + 4).join("\n"));
console.log(`Total: ${totalChecks} checks, ${totalDiff} differences`);
for (const suite of suites) {
  const data = JSON.parse(fs.readFileSync(path.join(OUT, suite, "results.json"), "utf8"));
  const diffs = data.entries.filter((e) => e.equal === false);
  for (const d of diffs.slice(0, 8)) console.log(`  DIFF ${suite} ${d.name} ${d.variant || ""} ${String(d.detail || "").slice(0, 220)}`);
}
