// One isolated lab per side: an internal Docker network, a stub service and a
// server container. Nothing is published; the runner attaches itself to both
// networks.
import path from "node:path";
import { fileURLToPath } from "node:url";
import { randomBytes } from "node:crypto";
import { chmodSync, cpSync, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { request } from "./http-client.ts";
import {
  ContainerOutput,
  connectSelf,
  containerChanges,
  containerIp,
  createContainer,
  createNetwork,
  disconnectSelf,
  dockerApi,
  imageExists,
  inspectContainer,
  removeContainer,
  removeNetwork,
  selfContainerId,
  startContainer,
  stopContainer,
  sweepStale,
} from "./docker-api.ts";

export const HERE = path.dirname(fileURLToPath(import.meta.url));
export const REPO_ROOT = path.resolve(HERE, "..", "..");
export const TMP_ROOT = path.join(HERE, ".tmp");
export const SEED_DB = path.join(HERE, "fixtures", "seed.sqlite3");
export const MANIFEST = path.join(HERE, "fixtures", "manifest.json");
/** The moment every scenario starts at; the fixture is an hour older. */
export const START_TIME = "2026-12-24 12:00:00";

/** The Rust server has no SIGTERM handler, so as process 1 it runs until it is
 * killed; one second is enough for a server that does stop by itself. */
const STOP_SECONDS = 1;

export const TLS_HOSTS = [
  "auth.openai.com",
  "api.openai.com",
  "api.anthropic.com",
  "platform.claude.com",
  "claude.ai",
  "api.search.brave.com",
  "api.exa.ai",
  "api.tavily.com",
];

export type Side = "a" | "b";

export interface SideHandle {
  side: Side;
  networkName: string;
  networkId: string;
  stubId: string;
  stubIp: string;
  serverId?: string;
  serverIp?: string;
  output?: ContainerOutput;
  dataDir?: string;
  clockDir?: string;
  starts: number;
}

export interface ServerOptions {
  /** An empty data directory instead of the fixture. */
  fresh?: boolean;
  /** Keep the data directory as it is (a restart). */
  keep?: boolean;
  env?: Record<string, string>;
  now?: string;
  /** Runs on the data directory before the server starts. */
  prepare?: (dbFile: string) => void;
  /** A server with only some routes may not have /healthz. */
  anyAnswer?: boolean;
}

export class Lab {
  runId = randomBytes(4).toString("hex");
  root = path.join(TMP_ROOT, this.runId);
  sides = new Map<Side, SideHandle>();
  selfId = selfContainerId();
  private networkSides: Side[];
  private cleaning: Promise<void> | null = null;

  noMail: boolean;

  constructor(options: { sides?: Side[]; images?: Partial<Record<Side, string>>; noMail?: boolean } = {}) {
    this.networkSides = options.sides ?? ["a", "b"];
    this.noMail = options.noMail ?? false;
  }

  async init(images: string[] = []) {
    const version = await dockerApi("GET", "/version");
    if (version.status !== 200) throw new Error(`Docker API unavailable: ${version.status} ${version.text}`);
    if (!this.selfId) throw new Error("run the harness in a container, as README.md shows (it joins the internal networks)");
    for (const image of images) {
      if (!(await imageExists(image))) throw new Error(`no such image: ${image} (nothing is pulled; build it first)`);
    }
    const swept = await sweepStale();
    if (swept.length > 0) console.log(`removed leftovers of an older run: ${swept.join(", ")}`);
    mkdirSync(this.root, { recursive: true });
    for (const side of this.networkSides) {
      const networkName = `rr-parity-${this.runId}-${side}`;
      const networkId = await createNetwork(networkName, this.runId);
      const handle: SideHandle = { side, networkName, networkId, stubId: "", stubIp: "", starts: 0 };
      this.sides.set(side, handle);
      await connectSelf(networkId, this.selfId);
      handle.stubId = await createContainer(`rr-parity-${this.runId}-${side}-stub`, {
        image: "node:22.23.4-bookworm-slim",
        network: networkName,
        alias: "stubs",
        runId: this.runId,
        entrypoint: ["node", "/parity/stub.ts"],
        binds: [`${HERE}:/parity:ro`, `${path.join(HERE, "certs")}:/parity-certs:ro`],
      });
      const output = await ContainerOutput.attach(handle.stubId);
      await startContainer(handle.stubId);
      handle.stubIp = containerIp(await inspectContainer(handle.stubId), networkName);
      await this.waitStub(handle, output);
    }
  }

  private async waitStub(handle: SideHandle, output: ContainerOutput) {
    const deadline = Date.now() + 10_000;
    let lastError = "";
    while (Date.now() < deadline) {
      try {
        const response = await request(handle.stubIp, 8099, "/__state", { timeoutMs: 500 });
        if (response.status === 200) return;
        lastError = `HTTP ${response.status}`;
      } catch (error) {
        lastError = String(error);
      }
      await sleep(50);
    }
    throw new Error(`stub ${handle.side} did not start: ${lastError}\n${output.tail()}`);
  }

  setClock(side: Side, now: string) {
    const dir = this.sides.get(side)!.clockDir!;
    // Renamed into place, so a reader never sees half a time.
    writeFileSync(path.join(dir, "next"), now);
    renameSync(path.join(dir, "next"), path.join(dir, "now"));
  }

  async startServer(side: Side, image: string, dataDir: string, nameSuffix: string, options: ServerOptions = {}): Promise<string> {
    const handle = this.sides.get(side)!;
    await this.stopServer(side);
    if (!options.keep) {
      rmSync(dataDir, { recursive: true, force: true });
      mkdirSync(path.join(dataDir, "pi-agent"), { recursive: true });
      if (!options.fresh) {
        cpSync(SEED_DB, path.join(dataDir, "recipes.sqlite3"));
        chmodSync(path.join(dataDir, "recipes.sqlite3"), 0o644);
      }
    }
    options.prepare?.(path.join(dataDir, "recipes.sqlite3"));
    handle.dataDir = dataDir;
    handle.clockDir = `${dataDir}-clock`;
    mkdirSync(handle.clockDir, { recursive: true });
    if (options.now || !existsSync(path.join(handle.clockDir, "now"))) this.setClock(side, options.now ?? START_TIME);
    const mailEnv: Record<string, string> = this.noMail ? {} : {
      RESEND_API_KEY: "re_parity_test_key",
      RESEND_BASE_URL: "http://stubs:8082",
      RESEND_FROM: "Recipe Repository <recipes@example.test>",
      PUBLIC_BASE_URL: "http://recipes.example.test",
    };
    const env: Record<string, string> = {
      DATABASE_URL: "sqlite:/data/recipes.sqlite3",
      APP_BIND: "0.0.0.0:3000",
      PI_CODING_AGENT_DIR: "/data/pi-agent",
      ...mailEnv,
      EMBEDDING_URL: "http://stubs:8080",
      CLOUD_SYNC_URL: "http://stubs:8083",
      NODE_EXTRA_CA_CERTS: "/parity-certs/ca.pem",
      RUST_LOG: "kindle_recipes=info",
      TZ: "UTC",
      HOME: "/tmp",
      // Blood side: the harness maps provider hostnames to its private TLS stub.
      ...(side === "b" ? { PARITY_ALLOW_PRIVATE_AI_HOSTS: "1" } : {}),
      // Fake yt-dlp and python3; ffmpeg, ffprobe and node stay real.
      PATH: "/parity-bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
      // The clock is a file, so a scenario can move it while the server runs.
      FAKETIME_TIMESTAMP_FILE: "/parity-clock/now",
      FAKETIME_NO_CACHE: "1",
      FAKETIME_DONT_FAKE_MONOTONIC: "1",
      ...(options.env ?? {}),
    };
    handle.starts += 1;
    const name = `rr-parity-${this.runId}-${side}-srv-${nameSuffix}-${handle.starts}`.slice(0, 120);
    const id = await createContainer(name, {
      image,
      network: handle.networkName,
      alias: "server",
      runId: this.runId,
      env,
      // A name without "=" takes the variable out of the image's own set.
      unsetEnv: ["FAKETIME"],
      extraHosts: ["www.instagram.com", ...TLS_HOSTS].map((host) => `${host}:${handle.stubIp}`),
      binds: [
        `${dataDir}:/data`,
        `${handle.clockDir}:/parity-clock:ro`,
        `${path.join(HERE, "certs")}:/parity-certs:ro`,
        `${path.join(HERE, "fake-bin")}:/parity-bin:ro`,
      ],
    });
    handle.serverId = id;
    handle.output = await ContainerOutput.attach(id);
    await startContainer(id);
    handle.serverIp = containerIp(await inspectContainer(id), handle.networkName);
    await this.waitHealth(side, options.anyAnswer ?? false);
    return handle.serverIp;
  }

  private async waitHealth(side: Side, anyAnswer: boolean) {
    const handle = this.sides.get(side)!;
    const deadline = Date.now() + 20_000;
    let lastError = "";
    while (Date.now() < deadline) {
      try {
        const response = await request(handle.serverIp!, 3000, "/healthz", { timeoutMs: 1000 });
        if (response.status === 200 || anyAnswer) return;
        lastError = `GET /healthz answered ${response.status}`;
      } catch (error) {
        lastError = String((error as Error).message ?? error);
      }
      const { State: state } = await inspectContainer(handle.serverId!);
      if (!state?.Running) {
        await sleep(50);
        throw new Error(
          `server ${side.toUpperCase()} exited while starting (exit code ${state?.ExitCode}${state?.Error ? `, ${state.Error}` : ""}). Its last output:\n${handle.output!.tail() || "(it printed nothing)"}`,
        );
      }
      await sleep(50);
    }
    throw new Error(`server ${side.toUpperCase()} did not answer on port 3000 within 20 s: ${lastError}. Its last output:\n${handle.output!.tail() || "(it printed nothing)"}`);
  }

  /** Stops and removes the server; returns what it left behind. */
  async stopServer(side: Side): Promise<{ log: string; tmp: string[]; exitCode: number } | null> {
    const handle = this.sides.get(side);
    if (!handle?.serverId) return null;
    const id = handle.serverId;
    handle.serverId = undefined;
    handle.serverIp = undefined;
    const left = { log: "", tmp: [] as string[], exitCode: 0 };
    try {
      await stopContainer(id, STOP_SECONDS);
      await Promise.race([handle.output?.ended, sleep(500)]);
      left.exitCode = (await inspectContainer(id)).State?.ExitCode ?? 0;
      left.log = handle.output?.text() ?? "";
      left.tmp = (await containerChanges(id)).map((change) => change.Path).filter((p) => p.startsWith("/tmp/")).sort();
    } finally {
      await removeContainer(id);
    }
    return left;
  }

  /** Files under the data directory, except SQLite's own. */
  dataFiles(side: Side): string[] {
    const dir = this.sides.get(side)?.dataDir;
    if (!dir || !existsSync(dir)) return [];
    return (readdirSync(dir, { recursive: true }) as string[]).filter((name) => !/^recipes\.sqlite3(-wal|-shm)?$/.test(name)).sort();
  }

  async stubControl(side: Side, action: string, body?: unknown): Promise<any> {
    const response = await request(this.sides.get(side)!.stubIp, 8099, `/__${action}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(body ?? {}),
    });
    if (response.status !== 200) throw new Error(`stub ${action} failed: ${response.status} ${response.body.toString()}`);
    return JSON.parse(response.body.toString("utf8"));
  }

  async resetStub(side: Side) {
    await this.stubControl(side, "reset");
  }

  async stubLog(side: Side): Promise<any[]> {
    const response = await request(this.sides.get(side)!.stubIp, 8099, "/__log", { timeoutMs: 5000 });
    if (response.status !== 200) throw new Error(`stub log failed: ${response.status}`);
    return JSON.parse(response.body.toString("utf8")).entries;
  }

  cleanup(): Promise<void> {
    this.cleaning ??= (async () => {
      const quietly = async (work: () => Promise<unknown>) => {
        try {
          await work();
        } catch {}
      };
      await Promise.all([...this.sides.values()].map(async (handle) => {
        if (handle.serverId) await quietly(() => removeContainer(handle.serverId!));
        if (handle.stubId) await quietly(() => removeContainer(handle.stubId));
        await quietly(() => disconnectSelf(handle.networkId, this.selfId!));
        await quietly(() => removeNetwork(handle.networkId));
      }));
      this.sides.clear();
      rmSync(this.root, { recursive: true, force: true });
    })();
    return this.cleaning;
  }

  /** Cleans up when the run is stopped from outside, `timeout` included. */
  cleanOnSignal() {
    for (const [signal, code] of [["SIGINT", 130], ["SIGTERM", 143], ["SIGHUP", 129]] as const) {
      process.once(signal, () => {
        this.cleanup().finally(() => process.exit(code));
      });
    }
  }
}

export function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export function loadManifest(): any {
  if (!existsSync(MANIFEST)) throw new Error("fixture manifest missing: run node blood/parity/seed.ts first");
  return JSON.parse(readFileSync(MANIFEST, "utf8"));
}
