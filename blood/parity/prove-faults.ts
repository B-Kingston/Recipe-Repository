// Runs the full parity suite once with planted differences injected into side
// B through the fault proxy. Every rule must fire and its scenario must fail.
import path from "node:path";
import { HERE, loadManifest } from "./lab.ts";
import { buildFaults } from "./faults.ts";
import { printSummary, runHarness } from "./runner.ts";

async function main() {
  const manifest = loadManifest();
  const faults = buildFaults(manifest);
  const jsonPath = path.join(HERE, "results", "faults.json");
  const results = await runHarness({
    a: "rr-parity-rust",
    b: "rr-parity-rust",
    jsonPath,
    verbose: true,
    quiet: false,
    faults,
    faultSide: "b",
  });
  printSummary(results);
  const fired = results.faults.fired as any[];
  const failedScenarios = new Set(
    results.scenarios.filter((s: any) => s.status === "failed").map((s: any) => s.id),
  );
  console.log("");
  console.log(`PLANTED FAULTS: ${faults.length} defined, ${fired.length} fired, ${failedScenarios.size} scenarios failed`);
  let ok = true;
  for (const fault of faults) {
    const hit = fired.find((entry) => entry.id === fault.id);
    const failed = hit ? failedScenarios.has(hit.scenario) : false;
    console.log(`${hit && failed ? "CAUGHT" : "MISSED"} ${fault.id} [${hit?.scenario ?? "?"}] ${fault.description}`);
    if (!hit || !failed) ok = false;
  }
  console.log(`JSON results: ${jsonPath}`);
  if (!ok) process.exit(1);
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
