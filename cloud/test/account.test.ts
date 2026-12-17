import { env } from "cloudflare:workers";
import { runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  type ResendMock,
  appFetch,
  authHeaders,
  changes,
  errorCode,
  installResendMock,
  makeDoc,
  pushDocs,
  putBlob,
  signIn,
  uniqueEmail,
  wrappedKey,
} from "./helpers.ts";

let resend: ResendMock;

beforeEach(() => {
  resend = installResendMock();
});

afterEach(() => {
  resend.restore();
});

describe("account, key and devices", () => {
  it("reads and updates the wrapped key and account summary", async () => {
    const email = uniqueEmail("account");
    const { token, accountId } = await signIn(resend, email);

    const account = await appFetch("/v1/account", {
      headers: authHeaders(token),
    });
    expect(account.status).toBe(200);
    expect(await account.json()).toEqual({
      devices: 1,
      hasPassphrase: false,
      notice: null,
    });

    const key = await appFetch("/v1/key", { headers: authHeaders(token) });
    expect(key.status).toBe(200);
    expect(await key.json()).toEqual({ wrapped: null });

    const wrapped = wrappedKey();
    const put = await appFetch("/v1/key", {
      method: "PUT",
      headers: {
        ...authHeaders(token),
        "content-type": "application/json",
      },
      body: JSON.stringify({ wrapped }),
    });
    expect(put.status).toBe(200);
    expect(await put.json()).toEqual({});

    const got = await appFetch("/v1/key", { headers: authHeaders(token) });
    expect(await got.json()).toEqual({ wrapped });

    const withKey = (await (
      await appFetch("/v1/account", { headers: authHeaders(token) })
    ).json()) as { hasPassphrase: boolean };
    expect(withKey.hasPassphrase).toBe(true);

    const bad = await appFetch("/v1/key", {
      method: "PUT",
      headers: {
        ...authHeaders(token),
        "content-type": "application/json",
      },
      body: JSON.stringify({ wrapped: { alg: "nope" } }),
    });
    expect(bad.status).toBe(400);
    expect(await errorCode(bad)).toBe("invalid_request");

    const clear = await appFetch("/v1/key", {
      method: "PUT",
      headers: {
        ...authHeaders(token),
        "content-type": "application/json",
      },
      body: JSON.stringify({ wrapped: null }),
    });
    expect(clear.status).toBe(200);
    const cleared = await appFetch("/v1/key", { headers: authHeaders(token) });
    expect(await cleared.json()).toEqual({ wrapped: null });

    await runInDurableObject(
      env.ACCOUNT.get(env.ACCOUNT.idFromName(accountId)),
      async (_instance, state) => {
        state.storage.sql.exec(
          "INSERT INTO meta (key, value) VALUES ('notice', 'Maintenance tonight') ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        );
      },
    );
    const withNotice = await appFetch("/v1/account", {
      headers: authHeaders(token),
    });
    expect(((await withNotice.json()) as { notice: string | null }).notice).toBe(
      "Maintenance tonight",
    );
  });

  it("lists devices, marks the caller and revokes tokens", async () => {
    const email = uniqueEmail("devices");
    const first = await signIn(resend, email, "Phone");
    const second = await signIn(resend, email, "Tablet");

    const list1 = (await (
      await appFetch("/v1/devices", { headers: authHeaders(first.token) })
    ).json()) as {
      devices: Array<{
        id: string;
        name: string;
        createdAt: string;
        lastSeenAt: string;
        current: boolean;
      }>;
    };
    expect(list1.devices).toHaveLength(2);
    expect(list1.devices.filter((d) => d.current)).toHaveLength(1);
    const phone = list1.devices.find((d) => d.name === "Phone")!;
    const tablet = list1.devices.find((d) => d.name === "Tablet")!;
    expect(phone.current).toBe(true);
    expect(tablet.current).toBe(false);
    expect(phone.id).toMatch(/^[0-9a-f-]{36}$/);
    expect(Date.parse(phone.createdAt)).toBeGreaterThan(0);
    expect(Date.parse(phone.lastSeenAt)).toBeGreaterThan(0);

    const list2 = (await (
      await appFetch("/v1/devices", { headers: authHeaders(second.token) })
    ).json()) as { devices: Array<{ id: string; current: boolean }> };
    expect(list2.devices.find((d) => d.id === tablet.id)?.current).toBe(true);

    const removed = await appFetch(`/v1/devices/${tablet.id}`, {
      method: "DELETE",
      headers: authHeaders(first.token),
    });
    expect(removed.status).toBe(200);
    expect(await removed.json()).toEqual({});

    const revoked = await appFetch("/v1/account", {
      headers: authHeaders(second.token),
    });
    expect(revoked.status).toBe(401);
    expect(await errorCode(revoked)).toBe("unauthorized");

    const remaining = (await (
      await appFetch("/v1/devices", { headers: authHeaders(first.token) })
    ).json()) as { devices: unknown[] };
    expect(remaining.devices).toHaveLength(1);

    const selfRevoke = await appFetch("/v1/device", {
      method: "DELETE",
      headers: authHeaders(first.token),
    });
    expect(selfRevoke.status).toBe(200);
    expect(await selfRevoke.json()).toEqual({});
    const afterSelf = await appFetch("/v1/account", {
      headers: authHeaders(first.token),
    });
    expect(afterSelf.status).toBe(401);

    const missingAuth = await appFetch("/v1/account");
    expect(missingAuth.status).toBe(401);
    expect(await errorCode(missingAuth)).toBe("unauthorized");

    const malformed = await appFetch("/v1/account", {
      headers: { authorization: "Bearer not.a.token" },
    });
    expect(malformed.status).toBe(401);
    expect(await errorCode(malformed)).toBe("unauthorized");
  });
});

describe("account deletion", () => {
  it("returns 410, removes the identity, cleans R2 and deletes the object", async () => {
    const email = uniqueEmail("delete");
    const phone = await signIn(resend, email, "Phone");
    const tablet = await signIn(resend, email, "Tablet");
    const oldAccountId = phone.accountId;
    expect(tablet.accountId).toBe(oldAccountId);

    const blob = "a".repeat(64);
    expect((await putBlob(phone.token, blob, new Uint8Array([1, 2, 3]))).status).toBe(
      200,
    );
    await appFetch("/v1/key", {
      method: "PUT",
      headers: {
        ...authHeaders(phone.token),
        "content-type": "application/json",
      },
      body: JSON.stringify({ wrapped: wrappedKey() }),
    });
    const docId = crypto.randomUUID();
    expect(
      (await pushDocs(phone.token, [makeDoc(docId, { blobs: [blob] })])).status,
    ).toBe(200);

    const deleted = await appFetch("/v1/account", {
      method: "DELETE",
      headers: authHeaders(phone.token),
    });
    expect(deleted.status).toBe(200);
    expect(await deleted.json()).toEqual({});

    for (const token of [phone.token, tablet.token]) {
      const gone = await appFetch("/v1/account", {
        headers: authHeaders(token),
      });
      expect(gone.status).toBe(410);
      expect(await errorCode(gone)).toBe("account_deleted");
    }

    const changesGone = await changes(phone.token);
    expect(changesGone.status).toBe(410);

    // The same email now starts a new, empty account.
    await resend.clear();
    const fresh = await signIn(resend, email, "New phone");
    expect(fresh.isNew).toBe(true);
    expect(fresh.accountId).not.toBe(oldAccountId);
    const freshAccount = (await (
      await appFetch("/v1/account", { headers: authHeaders(fresh.token) })
    ).json()) as { devices: number; hasPassphrase: boolean };
    expect(freshAccount).toEqual({
      devices: 1,
      hasPassphrase: false,
      notice: null,
    });
    const freshChanges = (await (
      await changes(fresh.token, "?since=0")
    ).json()) as { docs: unknown[] };
    expect(freshChanges.docs).toEqual([]);
    const freshKey = (await (
      await appFetch("/v1/key", { headers: authHeaders(fresh.token) })
    ).json()) as { wrapped: unknown };
    expect(freshKey.wrapped).toBeNull();

    const oldStub = env.ACCOUNT.get(env.ACCOUNT.idFromName(oldAccountId));
    const listedBefore = await env.BLOBS.list({
      prefix: `acct/${oldAccountId}/`,
    });
    if (listedBefore.objects.length > 0) {
      await runDurableObjectAlarm(oldStub);
    }
    const listed = await env.BLOBS.list({ prefix: `acct/${oldAccountId}/` });
    expect(listed.objects).toHaveLength(0);

    const leftover = await runInDurableObject(
      oldStub,
      async (_instance, state) => {
        const tables = state.storage.sql
          .exec(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('docs', 'devices', 'meta', 'blobs', 'identities')",
          )
          .toArray() as Array<{ name: string }>;
        let rows = 0;
        for (const table of tables) {
          const count = state.storage.sql
            .exec(`SELECT COUNT(*) AS n FROM ${table.name}`)
            .toArray()[0] as { n: number };
          rows += count.n;
        }
        return rows;
      },
    );
    expect(leftover).toBe(0);

    // The old token still reports the account as deleted after deleteAll().
    const afterCleanup = await appFetch("/v1/account", {
      headers: authHeaders(tablet.token),
    });
    expect(afterCleanup.status).toBe(410);
    expect(await errorCode(afterCleanup)).toBe("account_deleted");
  });

  it("removes an account that has not synced for a year", async () => {
    const email = uniqueEmail("inactive");
    const session = await signIn(resend, email, "Old phone");
    const oldAccountId = session.accountId;
    const blob = "b".repeat(64);
    expect(
      (await putBlob(session.token, blob, new Uint8Array([4, 5]))).status,
    ).toBe(200);
    const docId = crypto.randomUUID();
    expect(
      (await pushDocs(session.token, [makeDoc(docId, { blobs: [blob] })])).status,
    ).toBe(200);

    const stub = env.ACCOUNT.get(env.ACCOUNT.idFromName(oldAccountId));
    const old = new Date(Date.now() - 366 * 24 * 60 * 60 * 1000).toISOString();
    await runInDurableObject(stub, async (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE meta SET value = ? WHERE key = 'last_active_at'",
        old,
      );
    });
    expect(await runDurableObjectAlarm(stub)).toBe(true);

    const listed = await env.BLOBS.list({ prefix: `acct/${oldAccountId}/` });
    expect(listed.objects).toHaveLength(0);

    const gone = await appFetch("/v1/account", {
      headers: authHeaders(session.token),
    });
    expect(gone.status).toBe(410);
    expect(await errorCode(gone)).toBe("account_deleted");

    await resend.clear();
    const fresh = await signIn(resend, email, "New phone");
    expect(fresh.isNew).toBe(true);
    expect(fresh.accountId).not.toBe(oldAccountId);
  });
});

describe("live websocket", () => {
  it("broadcasts the next revision after a push", async () => {
    const { token } = await signIn(resend, uniqueEmail("live"));
    const live = await appFetch("/v1/live", {
      headers: {
        ...authHeaders(token),
        upgrade: "websocket",
        connection: "Upgrade",
      },
    });
    expect(live.status).toBe(101);
    const socket = live.webSocket;
    expect(socket).not.toBeNull();
    socket!.accept();

    const nextMessage = (): Promise<unknown> =>
      new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("message timeout")), 2000);
        socket!.addEventListener(
          "message",
          (event) => {
            clearTimeout(timer);
            resolve(JSON.parse(String(event.data)));
          },
          { once: true },
        );
      });

    const firstMessage = nextMessage();
    const docId = crypto.randomUUID();
    const push = await pushDocs(token, [makeDoc(docId)]);
    expect(push.status).toBe(200);
    expect(await firstMessage).toEqual({ next: 1 });

    const secondMessage = nextMessage();
    const update = await pushDocs(token, [
      makeDoc(docId, { baseRev: 1, body: "TWO" }),
    ]);
    expect(update.status).toBe(200);
    expect(await secondMessage).toEqual({ next: 2 });

    socket!.close(1000, "done");

    const unauth = await appFetch("/v1/live", {
      headers: { upgrade: "websocket" },
    });
    expect(unauth.status).toBe(401);
  });
});
