#!/usr/bin/env node
// Parity harness entry point; see README.md.
import { existsSync, readFileSync } from "node:fs";
import path from "node:path";
import { parseArgs } from "node:util";
import { HERE, REPO_ROOT } from "./lab.ts";
import { parseSourceRoutes } from "./routes-src.ts";
import { printSummary, runHarness } from "./runner.ts";

const USAGE = `usage: node blood/parity/run.ts --a IMAGE --b IMAGE [options]
  --only NAMES           scenarios or groups, comma separated
  --routes LIST          partial port: compare only these routes of B, given as
                         "GET /login,POST /login" or a file with one per line
  --ignore-tables NAMES  tables a partial port does not write yet (needs --routes)
  --migration FILE       B has this trigger migration, A has not
  --migration-0100 FILE  alias for --migration
  --migration-0033 FILE  alias for --migration
  --no-mail              start both servers without RESEND_API_KEY / mail env
  --json FILE            full results (default blood/parity/results/latest.json)
  --list                 scenarios and their routes
  --list-routes          every route of the source, as --routes wants them
  --quiet                only the summary`;

/** One route per line or comma; "#" starts a comment. */
function routeList(value: string): string[] {
  const text = existsSync(value) ? readFileSync(value, "utf8") : value.replaceAll(",", "\n");
  return text.split("\n").map((line) => line.replace(/#.*/, "").trim().replace(/\s+/g, " ")).filter(Boolean);
}

async function main() {
  const { values: args } = parseArgs({
    options: {
      a: { type: "string" }, b: { type: "string" }, only: { type: "string" }, routes: { type: "string" },
      "ignore-tables": { type: "string" }, "migration": { type: "string" }, "migration-0100": { type: "string" }, "migration-0033": { type: "string" }, json: { type: "string" },
      "no-mail": { type: "boolean" },
      list: { type: "boolean" }, "list-routes": { type: "boolean" }, quiet: { type: "boolean" }, help: { type: "boolean" },
    },
  });
  if (args.help) return console.log(USAGE);
  if (args["list-routes"]) return console.log(parseSourceRoutes(REPO_ROOT).map((route) => route.key).join("\n"));
  if (args.list) {
    const { scenarios } = await import("./scenarios.ts");
    for (const s of scenarios) console.log(`${s.group}/${s.id}: ${s.description}\n    ${s.routes.join(", ")}`);
    return;
  }
  if (!args.a || !args.b) throw new Error(`--a and --b are required\n${USAGE}`);
  for (const image of [args.a, args.b]) {
    // A running server cannot be reset, and port 3000 here is the live app.
    if (/^https?:/i.test(image)) throw new Error("--a and --b take image names; comparing running servers was removed");
  }
  if (args["ignore-tables"] && !args.routes) throw new Error("--ignore-tables is only for partial runs (--routes)");
  const jsonPath = path.resolve(args.json ?? path.join(HERE, "results", "latest.json"));
  const report = await runHarness({
    a: args.a, b: args.b, only: args.only, jsonPath, quiet: args.quiet,
    ported: args.routes ? routeList(args.routes) : undefined,
    ignoreTables: args["ignore-tables"]?.split(",").map((name) => name.trim()),
    migration33: args.migration ?? args["migration-0100"] ?? args["migration-0033"],
    noMail: args["no-mail"],
  });
  printSummary(report);
  console.log(`Results: ${path.relative(process.cwd(), jsonPath)}`);
  const { summary } = report;
  const gaps = !args.only && !args.routes && summary.undeclared.length + summary.stale.length + summary.neverRequested.length > 0;
  if (summary.failed > 0 || gaps) process.exitCode = 1;
}

main().catch((error) => {
  console.error(error?.message ?? error);
  process.exitCode = 2;
});
