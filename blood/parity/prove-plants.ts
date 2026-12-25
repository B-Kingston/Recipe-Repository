// Proof that the harness sees what it should: runs Rust against Rust with one
// planted difference at a time. Usage: prove-plants.ts [id,id…]
import { writeFileSync } from "node:fs";
import path from "node:path";
import { HERE } from "./lab.ts";
import { controls, plants } from "./plants.ts";
import { runHarness } from "./runner.ts";

const wanted = process.argv[2]?.split(",");
const chosen = [...controls, ...plants].filter((plant) => !wanted || wanted.includes(plant.id));
const image = "rr-parity-rust";
const report = await runHarness({ a: image, b: image, plants: chosen, quiet: true });
let missed = 0;
const lines: string[] = [];
for (const plant of chosen) {
  const result = report.scenarios.find((s: any) => s.plant === plant.id);
  const control = controls.includes(plant);
  const said = `${result.failure ?? ""}\n${result.diff ?? ""}`;
  const fired = plant.id === "control-relay" || plant.id === "control-rewrite" || report.plantsFired.includes(plant.id);
  const ok = fired && (control ? result.status === "passed" : result.status === "failed" && plant.expect.test(said));
  if (!ok) missed += 1;
  lines.push(`${ok ? (control ? "PASS " : "FOUND") : fired ? "MISSED" : "NEVER PLANTED"} ${plant.id}: ${plant.what}\n    ${result.status === "failed" ? result.failure : "no difference reported"}`);
  if (!ok) lines.push(said.split("\n").slice(0, 14).map((l) => `      ${l}`).join("\n"));
}
const summary = `${chosen.length - missed} of ${chosen.length} as they should be`;
console.log(lines.join("\n"), `\n${summary}`);
if (!wanted) writeFileSync(path.join(HERE, "results", "plants.txt"), `${lines.join("\n")}\n${summary}\n`);
if (missed > 0) process.exitCode = 1;
