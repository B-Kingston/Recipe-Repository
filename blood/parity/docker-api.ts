// Small Docker Engine API client over the mounted unix socket.
//
// The socket is root on this machine, and the machine runs live services. So
// this module refuses, before sending, anything but: creating a container or
// network named rr-parity-*, acting on one this process created (or, for the
// sweep, one that carries both our name and our label), attaching this
// process's own container to our networks, and binding folders of this harness.
import http from "node:http";
import { existsSync, readFileSync, realpathSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const SOCKET = "/var/run/docker.sock";
const HERE = path.dirname(fileURLToPath(import.meta.url));
const NAME = /^rr-parity-[A-Za-z0-9_.-]+$/;
const RUN_LABEL = "rr-parity";
/** Leftovers of a killed run are removed once they are this old. */
const STALE_SECONDS = 2 * 60 * 60;

const ownContainers = new Set<string>();
const ownNetworks = new Set<string>();

interface ApiResult {
  status: number;
  json: any;
  text: string;
}

export class Refused extends Error {}

/** Throws unless the call can only touch what the harness owns. */
export function assertAllowed(method: string, apiPath: string, body?: any) {
  const url = new URL(apiPath, "http://docker");
  const parts = url.pathname.split("/").filter(Boolean).map(decodeURIComponent);
  const deny = (why: string): never => {
    throw new Refused(`refused docker call ${method} ${apiPath}: ${why}`);
  };
  if (url.pathname.includes("..")) deny("path");
  const [kind, id, action] = parts;
  if (method === "GET" && (kind === "version" || (kind === "images" && action === "json"))) return;
  if (method === "GET" && parts.length === 2 && id === "json" && (kind === "containers")) return;
  if (method === "GET" && kind === "networks" && parts.length === 1) return;
  if (kind === "containers" && id === "create" && method === "POST") {
    if (!NAME.test(url.searchParams.get("name") ?? "")) deny("container name");
    const host = body?.HostConfig ?? {};
    for (const bind of host.Binds ?? []) {
      const source = String(bind).split(":")[0];
      const real = existsSync(source) ? realpathSync(source) : source;
      if (real !== HERE && !real.startsWith(`${HERE}/`)) deny(`bind outside the harness: ${source}`);
    }
    if (host.Privileged || host.PidMode || host.IpcMode || host.PortBindings || host.PublishAllPorts || host.Mounts || host.VolumesFrom || host.Devices) {
      deny("privileged option");
    }
    if (!NAME.test(host.NetworkMode ?? "")) deny("network mode");
    if (body?.User !== "1000:1000") deny("must run as 1000:1000");
    if (host.LogConfig?.Type !== "none") deny("log driver");
    return;
  }
  if (kind === "networks" && id === "create" && method === "POST") {
    if (!NAME.test(body?.Name ?? "") || body?.Internal !== true) deny("network name or not internal");
    return;
  }
  if (kind === "containers" && id) {
    if (ownContainers.has(id)) return;
    if (method === "GET" && action === "json" && id === selfContainerId()) return;
    deny("not a container of this run");
  }
  if (kind === "networks" && id) {
    if (!ownNetworks.has(id)) deny("not a network of this run");
    if ((action === "connect" || action === "disconnect") && body?.Container !== selfContainerId() && !ownContainers.has(body?.Container)) {
      deny("container to connect");
    }
    return;
  }
  deny("not on the allowed list");
}

export function dockerApi(method: string, apiPath: string, body?: unknown): Promise<ApiResult> {
  assertAllowed(method, apiPath, body);
  const payload = body === undefined ? undefined : Buffer.from(JSON.stringify(body));
  return new Promise((resolve, reject) => {
    const req = http.request(
      {
        socketPath: SOCKET,
        path: apiPath,
        method,
        headers: {
          host: "docker",
          ...(payload ? { "content-type": "application/json", "content-length": String(payload.length) } : {}),
        },
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on("data", (chunk: Buffer) => chunks.push(chunk));
        res.on("end", () => {
          const text = Buffer.concat(chunks).toString("utf8");
          let json: any = null;
          try {
            json = text ? JSON.parse(text) : null;
          } catch {}
          resolve({ status: res.statusCode ?? 0, json, text });
        });
      },
    );
    req.on("error", reject);
    if (payload) req.write(payload);
    req.end();
  });
}

export async function must(method: string, apiPath: string, body?: unknown): Promise<any> {
  const result = await dockerApi(method, apiPath, body);
  if (result.status < 200 || result.status >= 400) {
    throw new Error(`docker ${method} ${apiPath} -> ${result.status}: ${result.text.slice(0, 500)}`);
  }
  return result.json;
}

export function selfContainerId(): string | null {
  if (!existsSync("/.dockerenv")) return null;
  try {
    return readFileSync("/etc/hostname", "utf8").trim();
  } catch {
    return null;
  }
}

export async function imageExists(image: string): Promise<boolean> {
  return (await dockerApi("GET", `/images/${encodeURIComponent(image)}/json`)).status === 200;
}

export async function inspectContainer(id: string): Promise<any> {
  return must("GET", `/containers/${id}/json`);
}

export async function createNetwork(name: string, runId: string): Promise<string> {
  const json = await must("POST", "/networks/create", {
    Name: name,
    Driver: "bridge",
    Internal: true,
    Labels: { [RUN_LABEL]: runId },
  });
  ownNetworks.add(json.Id);
  return json.Id;
}

export async function removeNetwork(id: string): Promise<void> {
  await dockerApi("DELETE", `/networks/${id}`);
}

export async function connectSelf(networkId: string, containerId: string): Promise<void> {
  await must("POST", `/networks/${networkId}/connect`, { Container: containerId, EndpointConfig: {} });
}

export async function disconnectSelf(networkId: string, containerId: string): Promise<void> {
  await dockerApi("POST", `/networks/${networkId}/disconnect`, { Container: containerId, Force: true });
}

export interface ContainerSpec {
  image: string;
  network: string;
  alias: string;
  runId: string;
  binds: string[];
  env?: Record<string, string>;
  unsetEnv?: string[];
  entrypoint?: string[];
  extraHosts?: string[];
  memoryMb?: number;
}

export async function createContainer(name: string, spec: ContainerSpec): Promise<string> {
  const json = await must("POST", `/containers/create?name=${encodeURIComponent(name)}`, {
    Image: spec.image,
    User: "1000:1000",
    ...(spec.entrypoint ? { Entrypoint: spec.entrypoint } : {}),
    Env: [...Object.entries(spec.env ?? {}).map(([key, value]) => `${key}=${value}`), ...(spec.unsetEnv ?? [])],
    Labels: { [RUN_LABEL]: spec.runId },
    AttachStdout: true,
    AttachStderr: true,
    HostConfig: {
      Binds: spec.binds,
      NetworkMode: spec.network,
      ExtraHosts: spec.extraHosts ?? [],
      LogConfig: { Type: "none" },
      CapDrop: ["ALL"],
      SecurityOpt: ["no-new-privileges"],
      Memory: (spec.memoryMb ?? 2048) * 1024 * 1024,
      PidsLimit: 1024,
    },
    NetworkingConfig: { EndpointsConfig: { [spec.network]: { Aliases: [spec.alias] } } },
  });
  ownContainers.add(json.Id);
  return json.Id;
}

export async function startContainer(id: string): Promise<void> {
  await must("POST", `/containers/${id}/start`);
}

export async function stopContainer(id: string, timeout = 2): Promise<void> {
  await dockerApi("POST", `/containers/${id}/stop?t=${timeout}`);
}

export async function removeContainer(id: string): Promise<void> {
  await dockerApi("DELETE", `/containers/${id}?force=true&v=true`);
}

/** Files the container changed in its own file system (not in bind mounts). */
export async function containerChanges(id: string): Promise<{ Path: string; Kind: number }[]> {
  return (await must("GET", `/containers/${id}/changes`)) ?? [];
}

/** What a container prints, read live: with the "none" log driver nothing is
 * kept, so the stream has to be attached before the container starts. */
export class ContainerOutput {
  private data: Buffer = Buffer.alloc(0);
  private lines: Buffer[] = [];
  ended: Promise<void> = Promise.resolve();

  static async attach(id: string): Promise<ContainerOutput> {
    const apiPath = `/containers/${id}/attach?stream=1&stdout=1&stderr=1`;
    assertAllowed("POST", apiPath);
    const output = new ContainerOutput();
    await new Promise<void>((resolve, reject) => {
      const req = http.request({ socketPath: SOCKET, path: apiPath, method: "POST", headers: { host: "docker" } }, (res) => {
        output.ended = new Promise((end) => {
          res.on("end", end);
          res.on("close", end);
        });
        res.on("data", (chunk: Buffer) => output.push(chunk));
        res.on("error", () => {});
        if (res.statusCode === 200) resolve();
        else reject(new Error(`docker attach -> ${res.statusCode}`));
      });
      req.on("error", reject);
      req.end();
    });
    return output;
  }

  // Docker frames: one byte stream id, three zero bytes, a 32-bit length.
  private push(chunk: Buffer) {
    this.data = Buffer.concat([this.data, chunk]);
    while (this.data.length >= 8) {
      const size = this.data.readUInt32BE(4);
      if (this.data.length < 8 + size) break;
      this.lines.push(this.data.subarray(8, 8 + size));
      this.data = this.data.subarray(8 + size);
    }
  }

  text(): string {
    return Buffer.concat(this.lines).toString("utf8").replace(/\u001b\[[0-9;]*m/g, "");
  }

  tail(lines = 25): string {
    return this.text().trimEnd().split("\n").slice(-lines).map((line) => line.slice(0, 600)).join("\n");
  }
}

export function containerIp(inspect: any, networkName: string): string {
  const ip = inspect?.NetworkSettings?.Networks?.[networkName]?.IPAddress;
  if (!ip) throw new Error(`container has no IP on ${networkName}`);
  return ip;
}

/** Removes what a killed run left behind: only objects that carry our label,
 * have our name and are older than any run. */
export async function sweepStale(): Promise<string[]> {
  const removed: string[] = [];
  const filters = encodeURIComponent(JSON.stringify({ label: [RUN_LABEL] }));
  const stale = (seconds: number) => Date.now() / 1000 - seconds > STALE_SECONDS;
  for (const item of (await must("GET", `/containers/json?all=1&filters=${filters}`)) ?? []) {
    const name = String(item.Names?.[0] ?? "").replace(/^\//, "");
    if (!NAME.test(name) || !item.Labels?.[RUN_LABEL] || !stale(item.Created)) continue;
    ownContainers.add(item.Id);
    await removeContainer(item.Id);
    removed.push(name);
  }
  for (const item of (await must("GET", `/networks?filters=${filters}`)) ?? []) {
    if (!NAME.test(item.Name) || !item.Labels?.[RUN_LABEL] || !stale(Date.parse(item.Created) / 1000)) continue;
    ownNetworks.add(item.Id);
    await removeNetwork(item.Id);
    removed.push(item.Name);
  }
  return removed;
}
