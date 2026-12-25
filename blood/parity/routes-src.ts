// Parses the route tables straight out of src/main.rs (`routes`) and
// src/sync.rs (`v1_router`) so the coverage check fails when either grows a
// route no scenario names.
import { readFileSync } from "node:fs";
import path from "node:path";

export interface RouteDef {
  method: string;
  path: string;
  key: string;
}

const METHODS = ["get", "post", "put", "delete", "head", "patch", "options"];

function extractFunctionBody(source: string, marker: string): string {
  const start = source.indexOf(marker);
  if (start === -1) throw new Error(`route function marker not found: ${marker}`);
  let index = source.indexOf("{", start + marker.length);
  if (index === -1) throw new Error(`route function body not found: ${marker}`);
  let depth = 0;
  let inString = false;
  let inLineComment = false;
  let inBlockComment = false;
  for (let i = index; i < source.length; i += 1) {
    const ch = source[i];
    const next = source[i + 1];
    if (inLineComment) {
      if (ch === "\n") inLineComment = false;
      continue;
    }
    if (inBlockComment) {
      if (ch === "*" && next === "/") {
        inBlockComment = false;
        i += 1;
      }
      continue;
    }
    if (inString) {
      if (ch === "\\") {
        i += 1;
      } else if (ch === '"') {
        inString = false;
      }
      continue;
    }
    if (ch === "/" && next === "/") {
      inLineComment = true;
      i += 1;
      continue;
    }
    if (ch === "/" && next === "*") {
      inBlockComment = true;
      i += 1;
      continue;
    }
    if (ch === '"') {
      inString = true;
      continue;
    }
    if (ch === "{") depth += 1;
    else if (ch === "}") {
      depth -= 1;
      if (depth === 0) return source.slice(index, i + 1);
    }
  }
  throw new Error(`unterminated route function body: ${marker}`);
}

function splitTopLevelArgs(text: string): string[] {
  const args: string[] = [];
  let depth = 0;
  let current = "";
  let inString = false;
  for (let i = 0; i < text.length; i += 1) {
    const ch = text[i];
    if (inString) {
      current += ch;
      if (ch === "\\") {
        current += text[i + 1] ?? "";
        i += 1;
      } else if (ch === '"') {
        inString = false;
      }
      continue;
    }
    if (ch === '"') {
      inString = true;
      current += ch;
      continue;
    }
    if (ch === "(" || ch === "[" || ch === "{") depth += 1;
    if (ch === ")" || ch === "]" || ch === "}") depth -= 1;
    if (ch === "," && depth === 0) {
      args.push(current.trim());
      current = "";
    } else {
      current += ch;
    }
  }
  if (current.trim()) args.push(current.trim());
  return args;
}

function parseRouteCalls(body: string): { path: string; methods: string[] }[] {
  const result: { path: string; methods: string[] }[] = [];
  const routerRe = /\.route\s*\(/g;
  let match: RegExpExecArray | null;
  while ((match = routerRe.exec(body))) {
    const open = body.indexOf("(", match.index);
    let depth = 0;
    let inString = false;
    let end = -1;
    for (let i = open; i < body.length; i += 1) {
      const ch = body[i];
      if (inString) {
        if (ch === "\\") i += 1;
        else if (ch === '"') inString = false;
        continue;
      }
      if (ch === '"') inString = true;
      else if (ch === "(") depth += 1;
      else if (ch === ")") {
        depth -= 1;
        if (depth === 0) {
          end = i;
          break;
        }
      }
    }
    if (end === -1) continue;
    const inner = body.slice(open + 1, end);
    const args = splitTopLevelArgs(inner);
    if (args.length === 0) continue;
    const pathMatch = /^"([^"]+)"$/.exec(args[0]);
    if (!pathMatch) continue;
    const handler = args.slice(1).join(",");
    const methods = new Set<string>();
    for (const method of METHODS) {
      const re = new RegExp(`(?:^|[^A-Za-z0-9_])${method}\\s*\\(`);
      if (re.test(handler)) methods.add(method.toUpperCase());
    }
    result.push({ path: pathMatch[1], methods: [...methods] });
  }
  return result;
}

export function parseSourceRoutes(repoRoot: string): RouteDef[] {
  const mainSource = readFileSync(path.join(repoRoot, "src", "main.rs"), "utf8");
  const syncSource = readFileSync(path.join(repoRoot, "src", "sync.rs"), "utf8");
  const routesBody = extractFunctionBody(mainSource, "fn routes(state: Arc<AppState>) -> Router");
  const v1Body = extractFunctionBody(syncSource, "pub(crate) fn v1_router(state: Arc<AppState>) -> Router");
  const defs: RouteDef[] = [];
  for (const source of [routesBody, v1Body]) {
    for (const { path: routePath, methods } of parseRouteCalls(source)) {
      for (const method of methods) {
        defs.push({ method, path: routePath, key: `${method} ${routePath}` });
      }
    }
  }
  if (routesBody.includes("nest_service(\"/static\"")) {
    defs.push({ method: "GET", path: "/static/{*rest}", key: "GET /static/{*rest}" });
  }
  // Keep one entry per key, in source order.
  const seen = new Set<string>();
  return defs.filter((def) => {
    if (seen.has(def.key)) return false;
    seen.add(def.key);
    return true;
  });
}

export function pathPatternToRegex(pattern: string): RegExp {
  if (pattern.endsWith("/{*rest}")) {
    const prefix = pattern.slice(0, -"/{*rest}".length);
    return new RegExp(`^${escape(prefix)}(?:/.*)?$`);
  }
  let out = "^";
  let last = 0;
  const paramRe = /\{[^/}]+\}/g;
  let match: RegExpExecArray | null;
  while ((match = paramRe.exec(pattern))) {
    out += escape(pattern.slice(last, match.index));
    out += "[^/]+";
    last = match.index + match[0].length;
  }
  out += escape(pattern.slice(last));
  out += "$";
  return new RegExp(out);
}

function escape(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

export function matchRoute(routes: RouteDef[], method: string, requestPath: string): RouteDef | undefined {
  const pathOnly = requestPath.split("?")[0].split("#")[0];
  return routes.find((route) => route.method === method.toUpperCase() && pathPatternToRegex(route.path).test(pathOnly));
}

export function routeParamNames(pattern: string): string[] {
  return [...pattern.matchAll(/\{([^/}]+)\}/g)].map((m) => m[1]);
}
