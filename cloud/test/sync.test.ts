import { env } from "cloudflare:workers";
import { runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  type ResendMock,
  appFetch,
  authHeaders,
  changes,
  errorCode,
  getBlob,
  headBlob,
  installResendMock,
  makeDoc,
  pushDocs,
  putBlob,
  signIn,
  uniqueEmail,
} from "./helpers.ts";

let resend: ResendMock;

beforeEach(() => {
  resend = installResendMock();
});

afterEach(() => {
  resend.restore();
});

async function newAccount(): Promise<{ token: string; accountId: string }> {
  const session = await signIn(resend, uniqueEmail("sync"));
  return { token: session.token, accountId: session.accountId };
}

function accountStub(accountId: string) {
  return env.ACCOUNT.get(env.ACCOUNT.idFromName(accountId));
}

async function setMeta(
  accountId: string,
  key: string,
  value: string,
): Promise<void> {
  await runInDurableObject(accountStub(accountId), async (_instance, state) => {
    state.storage.sql.exec(
      "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value,
    );
  });
}

function blobId(seed: string): string {
  return seed.repeat(64).slice(0, 64);
}

describe("blobs", () => {
  it("uploads, heads, gets and overwrites idempotently", async () => {
    const { token } = await newAccount();
    const id = blobId("a");
    const bytes = new Uint8Array([1, 2, 3, 4, 5]);

    expect((await headBlob(token, id)).status).toBe(404);
    expect((await getBlob(token, id)).status).toBe(404);

    const put = await putBlob(token, id, bytes);
    expect(put.status).toBe(200);
    expect(await put.json()).toEqual({});

    const head = await headBlob(token, id);
    expect(head.status).toBe(200);
    expect(head.headers.get("content-length")).toBe("5");

    const get = await getBlob(token, id);
    expect(get.status).toBe(200);
    expect(Array.from(new Uint8Array(await get.arrayBuffer()))).toEqual([
      1, 2, 3, 4, 5,
    ]);

    const again = await putBlob(token, id, bytes);
    expect(again.status).toBe(200);
    const after = await getBlob(token, id);
    expect(Array.from(new Uint8Array(await after.arrayBuffer()))).toEqual([
      1, 2, 3, 4, 5,
    ]);

    const bad = await putBlob(token, "not-a-blob", bytes);
    expect(bad.status).toBe(400);
    expect(await errorCode(bad)).toBe("invalid_request");
  });

  it("rejects a blob over 10 MB and one that would exceed the 2 GB account quota", async () => {
    const { token, accountId } = await newAccount();
    const tooBig = new Uint8Array(10 * 1024 * 1024 + 1);
    const response = await putBlob(token, blobId("b"), tooBig);
    expect(response.status).toBe(413);
    expect(await errorCode(response)).toBe("quota");

    await setMeta(accountId, "blob_bytes", String(2 * 1024 * 1024 * 1024));
    const full = await putBlob(token, blobId("c"), new Uint8Array([1, 2]));
    expect(full.status).toBe(413);
    expect(await errorCode(full)).toBe("quota");
  });
});

describe("push and changes", () => {
  it("pushes, pages changes, reports conflicts and accepts all-or-nothing batches", async () => {
    const { token, accountId } = await newAccount();
    const id1 = crypto.randomUUID();
    const id2 = crypto.randomUUID();

    const first = await pushDocs(token, [makeDoc(id1, { body: "BODY1" })]);
    expect(first.status).toBe(200);
    expect(await first.json()).toEqual({ revs: { [id1]: 1 }, next: 1 });

    const page = await changes(token, "?since=0&limit=10");
    expect(page.status).toBe(200);
    expect(await page.json()).toEqual({
      docs: [
        {
          id: id1,
          kind: "recipe",
          rev: 1,
          deleted: false,
          blobs: [],
          body: "BODY1",
        },
      ],
      next: 1,
      more: false,
      reset: false,
    });

    const conflict = await pushDocs(token, [
      makeDoc(id1, { body: "STALE", baseRev: 0 }),
    ]);
    expect(conflict.status).toBe(409);
    const conflictBody = (await conflict.json()) as {
      code: string;
      conflicts: unknown[];
    };
    expect(conflictBody.code).toBe("conflict");
    expect(conflictBody.conflicts).toEqual([
      {
        id: id1,
        kind: "recipe",
        rev: 1,
        deleted: false,
        blobs: [],
        body: "BODY1",
      },
    ]);

    const mixed = await pushDocs(token, [
      makeDoc(id2, { baseRev: 0 }),
      makeDoc(id1, { body: "STALE", baseRev: 0 }),
    ]);
    expect(mixed.status).toBe(409);
    const afterMixed = (await (await changes(token, "?since=1")).json()) as {
      docs: unknown[];
      next: number;
    };
    expect(afterMixed.docs).toEqual([]);
    expect(afterMixed.next).toBe(1);

    const update = await pushDocs(token, [
      makeDoc(id1, { baseRev: 1, body: "BODY2" }),
    ]);
    expect(update.status).toBe(200);
    expect(await update.json()).toEqual({ revs: { [id1]: 2 }, next: 2 });

    const tombstone = await pushDocs(token, [
      makeDoc(id1, {
        baseRev: 2,
        deleted: true,
        body: null,
        blobs: [],
      }),
    ]);
    expect(tombstone.status).toBe(200);
    expect(await tombstone.json()).toEqual({ revs: { [id1]: 3 }, next: 3 });

    const tombstonePage = await changes(token, "?since=2");
    expect(await tombstonePage.json()).toEqual({
      docs: [
        {
          id: id1,
          kind: "recipe",
          rev: 3,
          deleted: true,
          blobs: [],
          body: null,
        },
      ],
      next: 3,
      more: false,
      reset: false,
    });

    const staleOnTombstone = await pushDocs(token, [
      makeDoc(id1, { baseRev: 2, body: "LATE" }),
    ]);
    expect(staleOnTombstone.status).toBe(409);

    const revived = await pushDocs(token, [
      makeDoc(id1, { baseRev: 0, body: "REVIVED" }),
    ]);
    expect(revived.status).toBe(200);
    expect(await revived.json()).toEqual({ revs: { [id1]: 4 }, next: 4 });

    const since2 = await changes(token, "?since=2");
    expect(await since2.json()).toEqual({
      docs: [
        {
          id: id1,
          kind: "recipe",
          rev: 4,
          deleted: false,
          blobs: [],
          body: "REVIVED",
        },
      ],
      next: 4,
      more: false,
      reset: false,
    });

    // The account remains usable after conflicts.
    const account = await appFetch("/v1/account", {
      headers: authHeaders(token),
    });
    expect(account.status).toBe(200);
    void accountId;
  });

  it("returns 422 for a missing blob and still refuses the whole batch", async () => {
    const { token } = await newAccount();
    const id = crypto.randomUUID();
    const missing = blobId("d");
    const response = await pushDocs(token, [
      makeDoc(id, { blobs: [missing] }),
    ]);
    expect(response.status).toBe(422);
    const body = (await response.json()) as { code: string; blobs: string[] };
    expect(body.code).toBe("missing_blob");
    expect(body.blobs).toEqual([missing]);

    const after = (await (await changes(token, "?since=0")).json()) as {
      docs: unknown[];
      next: number;
    };
    expect(after.docs).toEqual([]);
    expect(after.next).toBe(0);

    expect((await putBlob(token, missing, new Uint8Array([9]))).status).toBe(200);
    const ok = await pushDocs(token, [makeDoc(id, { blobs: [missing] })]);
    expect(ok.status).toBe(200);
    expect(await ok.json()).toEqual({ revs: { [id]: 1 }, next: 1 });
  });

  it("validates envelopes, kinds, ids and batch limits", async () => {
    const { token } = await newAccount();
    const id = crypto.randomUUID();

    const badKind = await pushDocs(token, [makeDoc(id, { kind: "ai-login" })]);
    expect(badKind.status).toBe(400);
    expect(await errorCode(badKind)).toBe("invalid_request");

    const uppercaseId = crypto.randomUUID().toUpperCase();
    const badId = await pushDocs(token, [makeDoc(uppercaseId)]);
    expect(badId.status).toBe(400);

    const badTombstone = await pushDocs(token, [
      makeDoc(id, {
        deleted: true,
        body: null,
        blobs: [blobId("e")],
      }),
    ]);
    expect(badTombstone.status).toBe(400);

    const duplicateId = await pushDocs(token, [makeDoc(id), makeDoc(id)]);
    expect(duplicateId.status).toBe(400);

    const tooMany = Array.from({ length: 101 }, () => makeDoc(crypto.randomUUID()));
    const tooManyResponse = await pushDocs(token, tooMany);
    expect(tooManyResponse.status).toBe(413);
    expect(await errorCode(tooManyResponse)).toBe("quota");

    const hugeBody = "A".repeat(4 * 1024 * 1024 + 1);
    const hugeResponse = await pushDocs(token, [
      makeDoc(id, { body: hugeBody }),
    ]);
    expect(hugeResponse.status).toBe(413);
    expect(await errorCode(hugeResponse)).toBe("quota");
  });

  it("enforces the 2,000 pushes/day limit and resets it on a new UTC day", async () => {
    const { token, accountId } = await newAccount();
    const today = new Date().toISOString().slice(0, 10);
    await setMeta(accountId, "push_day", today);
    await setMeta(accountId, "push_count", "2000");

    const id = crypto.randomUUID();
    const limited = await pushDocs(token, [makeDoc(id)]);
    expect(limited.status).toBe(429);
    expect(await errorCode(limited)).toBe("rate_limited");

    await setMeta(accountId, "push_day", "2000-01-01");
    const nextDay = await pushDocs(token, [makeDoc(id)]);
    expect(nextDay.status).toBe(200);
    expect(await nextDay.json()).toEqual({ revs: { [id]: 1 }, next: 1 });
  });

  it("enforces the 20,000 document quota", async () => {
    const { token, accountId } = await newAccount();
    await runInDurableObject(accountStub(accountId), async (_instance, state) => {
      state.storage.sql.exec(`
        INSERT INTO docs (id, kind, rev, deleted, blobs, body, updated_at)
        WITH RECURSIVE cnt(x) AS (
          SELECT 1
          UNION ALL
          SELECT x + 1 FROM cnt WHERE x < 20000
        )
        SELECT printf('00000000-0000-4000-8000-%012d', x), 'note', x, 0,
               '[]', 'QQ==', '2020-01-01T00:00:00.000Z'
        FROM cnt
      `);
    });
    const seeded = await runInDurableObject(accountStub(accountId), async (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT COUNT(*) AS n FROM docs")
        .toArray()[0] as { n: number };
      return row.n;
    });
    expect(seeded).toBe(20000);
    const id = crypto.randomUUID();
    const response = await pushDocs(token, [makeDoc(id)]);
    expect(response.status).toBe(413);
    expect(await errorCode(response)).toBe("quota");
  });

  it("pages changes and signals reset after old tombstones are pruned", async () => {
    const { token, accountId } = await newAccount();
    const ids = [crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID()];
    const pushed = await pushDocs(token, ids.map((id) => makeDoc(id)));
    expect(pushed.status).toBe(200);
    expect(await pushed.json()).toEqual({
      revs: { [ids[0]]: 1, [ids[1]]: 2, [ids[2]]: 3 },
      next: 3,
    });

    const firstPage = (await (
      await changes(token, "?since=0&limit=2")
    ).json()) as {
      docs: Array<{ id: string; rev: number }>;
      next: number;
      more: boolean;
      reset: boolean;
    };
    expect(firstPage.docs.map((d) => d.rev)).toEqual([1, 2]);
    expect(firstPage.next).toBe(2);
    expect(firstPage.more).toBe(true);
    expect(firstPage.reset).toBe(false);

    const secondPage = (await (
      await changes(token, "?since=2&limit=2")
    ).json()) as {
      docs: Array<{ id: string; rev: number }>;
      next: number;
      more: boolean;
    };
    expect(secondPage.docs.map((d) => d.rev)).toEqual([3]);
    expect(secondPage.next).toBe(3);
    expect(secondPage.more).toBe(false);

    const empty = (await (await changes(token, "?since=3")).json()) as {
      docs: unknown[];
      next: number;
      more: boolean;
    };
    expect(empty).toEqual({ docs: [], next: 3, more: false, reset: false });

    const tomb = await pushDocs(token, [
      makeDoc(ids[2], { baseRev: 3, deleted: true, body: null }),
    ]);
    expect(tomb.status).toBe(200);
    expect(await tomb.json()).toEqual({ revs: { [ids[2]]: 4 }, next: 4 });

    const old = new Date(Date.now() - 181 * 24 * 60 * 60 * 1000).toISOString();
    await runInDurableObject(accountStub(accountId), async (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE docs SET updated_at = ? WHERE id = ?",
        old,
        ids[2],
      );
    });

    const reset = (await (await changes(token, "?since=3&limit=10")).json()) as {
      docs: unknown[];
      next: number;
      more: boolean;
      reset: boolean;
    };
    expect(reset).toEqual({ docs: [], next: 3, more: false, reset: true });

    const afterPrune = (await (await changes(token, "?since=4")).json()) as {
      reset: boolean;
    };
    expect(afterPrune.reset).toBe(false);

    const full = (await (await changes(token, "?since=0")).json()) as {
      docs: Array<{ rev: number }>;
      reset: boolean;
    };
    expect(full.reset).toBe(false);
    expect(full.docs.map((d) => d.rev)).toEqual([1, 2]);
  });
});

describe("blob refcounts and GC", () => {
  it("schedules GC when refs drop to zero and deletes after 24 hours", async () => {
    const { token, accountId } = await newAccount();
    const id = blobId("f");
    const blob = new Uint8Array([7, 8, 9]);
    expect((await putBlob(token, id, blob)).status).toBe(200);

    const docId = crypto.randomUUID();
    const push = await pushDocs(token, [
      makeDoc(docId, { blobs: [id] }),
    ]);
    expect(push.status).toBe(200);

    const stub = accountStub(accountId);
    const refs1 = await runInDurableObject(stub, async (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT refs FROM blobs WHERE id = ?", id)
        .toArray()[0] as { refs: number };
      return row.refs;
    });
    expect(refs1).toBe(1);

    const unref = await pushDocs(token, [
      makeDoc(docId, { baseRev: 1, body: "UPDATED", blobs: [] }),
    ]);
    expect(unref.status).toBe(200);
    const afterUnref = await runInDurableObject(stub, async (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT refs FROM blobs WHERE id = ?", id)
        .toArray()[0] as { refs: number };
      const alarm = await state.storage.getAlarm();
      return { refs: row.refs, alarm };
    });
    expect(afterUnref.refs).toBe(0);
    expect(afterUnref.alarm).not.toBeNull();
    expect(afterUnref.alarm as number).toBeGreaterThan(Date.now() + 23 * 3600 * 1000);

    // Running the alarm before 24 hours has passed keeps the blob.
    expect(await runDurableObjectAlarm(stub)).toBe(true);
    expect((await headBlob(token, id)).status).toBe(200);

    const old = new Date(Date.now() - 25 * 3600 * 1000).toISOString();
    await runInDurableObject(stub, async (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE blobs SET created_at = ? WHERE id = ?",
        old,
        id,
      );
    });
    expect(await runDurableObjectAlarm(stub)).toBe(true);
    expect((await headBlob(token, id)).status).toBe(404);
    const afterGc = await runInDurableObject(stub, async (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT COUNT(*) AS n FROM blobs WHERE id = ?", id)
        .toArray()[0] as { n: number };
      const meta = state.storage.sql
        .exec("SELECT value FROM meta WHERE key = 'blob_bytes'")
        .toArray()[0] as { value: string };
      const alarm = await state.storage.getAlarm();
      return { rows: row.n, bytes: Number(meta.value), alarm };
    });
    expect(afterGc.rows).toBe(0);
    expect(afterGc.bytes).toBe(0);
    // Only the far-future inactivity alarm remains.
    expect(afterGc.alarm).not.toBeNull();
    expect(afterGc.alarm as number).toBeGreaterThan(
      Date.now() + 364 * 24 * 3600 * 1000,
    );
  });

  it("does not collect a blob that is referenced again", async () => {
    const { token, accountId } = await newAccount();
    const id = blobId("9");
    expect((await putBlob(token, id, new Uint8Array([1]))).status).toBe(200);
    const docId = crypto.randomUUID();
    await pushDocs(token, [makeDoc(docId, { blobs: [id] })]);
    await pushDocs(token, [makeDoc(docId, { baseRev: 1, blobs: [] })]);
    const back = await pushDocs(token, [
      makeDoc(docId, { baseRev: 2, blobs: [id] }),
    ]);
    expect(back.status).toBe(200);

    const stub = accountStub(accountId);
    const old = new Date(Date.now() - 25 * 3600 * 1000).toISOString();
    await runInDurableObject(stub, async (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE blobs SET created_at = ? WHERE id = ?",
        old,
        id,
      );
    });
    await runDurableObjectAlarm(stub);
    expect((await headBlob(token, id)).status).toBe(200);
    const refs = await runInDurableObject(stub, async (_instance, state) => {
      const row = state.storage.sql
        .exec("SELECT refs FROM blobs WHERE id = ?", id)
        .toArray()[0] as { refs: number };
      return row.refs;
    });
    expect(refs).toBe(1);
  });
});
