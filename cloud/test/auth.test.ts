import { env } from "cloudflare:workers";
import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  type ResendMock,
  decodeAccountId,
  errorCode,
  extractCode,
  installResendMock,
  nextIp,
  signIn,
  startAuth,
  uniqueEmail,
  verifyCode,
} from "./helpers.ts";

let resend: ResendMock;

beforeEach(() => {
  resend = installResendMock();
});

afterEach(() => {
  resend.restore();
});

async function emailIdKey(email: string): Promise<string> {
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode("test-pepper-not-for-production"),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const mac = await crypto.subtle.sign(
    "HMAC",
    key,
    new TextEncoder().encode(email.trim().toLowerCase()),
  );
  return Array.from(new Uint8Array(mac))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

describe("sign-in", () => {
  it("normalises the email, sends the minimal code email and verifies the code", async () => {
    const response = await startAuth("  Person@Example.COM ");
    expect(response.status).toBe(202);
    expect(await response.json()).toEqual({});

    expect(resend.sent).toHaveLength(1);
    const mail = resend.sent[0];
    expect(mail.to).toEqual(["person@example.com"]);
    expect(mail.subject).toBe("Your Recipe Repository code");
    expect(mail.from).toBe("Recipe Repository <noreply@example.test>");
    expect(mail.authorization).toBe("Bearer re_test_key");
    expect(mail.text).toContain("If you didn't ask, ignore this.");
    const code = extractCode(mail.text);
    expect(code).toMatch(/^\d{8}$/);

    const verify = await verifyCode(" PERSON@example.com ", code, "Pixel");
    expect(verify.status).toBe(200);
    const data = (await verify.json()) as { token: string; isNew: boolean };
    expect(data.isNew).toBe(true);
    expect(data.token.split(".")).toHaveLength(2);
    const accountId = decodeAccountId(data.token);
    expect(accountId).toMatch(
      /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/,
    );
  });

  it("returns the same account for a later sign-in with a new device", async () => {
    const email = uniqueEmail("same");
    const first = await signIn(resend, email, "Phone");
    const second = await signIn(resend, email, "Tablet");
    expect(first.isNew).toBe(true);
    expect(second.isNew).toBe(false);
    expect(second.accountId).toBe(first.accountId);
    expect(second.token).not.toBe(first.token);
  });

  it("rejects a wrong code, accepts the right one once, and then rejects reuse", async () => {
    const email = uniqueEmail("once");
    const start = await startAuth(email);
    expect(start.status).toBe(202);
    const code = resend.lastCode();
    const wrong = code === "00000000" ? "00000001" : "00000000";

    const bad = await verifyCode(email, wrong);
    expect(bad.status).toBe(401);
    expect(await errorCode(bad)).toBe("bad_code");

    const good = await verifyCode(email, code);
    expect(good.status).toBe(200);

    const reuse = await verifyCode(email, code);
    expect(reuse.status).toBe(401);
    expect(await errorCode(reuse)).toBe("bad_code");
  });

  it("invalidates a code after five wrong tries", async () => {
    const email = uniqueEmail("tries");
    await startAuth(email);
    const code = resend.lastCode();
    const wrong = code === "00000000" ? "00000001" : "00000000";
    for (let i = 0; i < 5; i++) {
      const response = await verifyCode(email, wrong);
      expect(response.status).toBe(401);
    }
    const response = await verifyCode(email, code);
    expect(response.status).toBe(401);
    expect(await errorCode(response)).toBe("bad_code");
  });

  it("rejects an expired code", async () => {
    const email = uniqueEmail("expiry");
    await startAuth(email);
    const code = resend.lastCode();
    const idKey = await emailIdKey(email);
    const stub = env.IDENTITY.get(env.IDENTITY.idFromName(idKey));
    await runInDurableObject(stub, async (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE state SET code_expires_at = ? WHERE id = 1",
        Date.now() - 1,
      );
    });
    const response = await verifyCode(email, code);
    expect(response.status).toBe(401);
    expect(await errorCode(response)).toBe("bad_code");
  });

  it("limits codes per address to five an hour while still answering 202", async () => {
    const email = uniqueEmail("address-limit");
    for (let i = 0; i < 5; i++) {
      const response = await startAuth(email, { ip: nextIp() });
      expect(response.status).toBe(202);
    }
    expect(resend.sent).toHaveLength(5);
    const limited = await startAuth(email, { ip: nextIp() });
    expect(limited.status).toBe(202);
    expect(await limited.json()).toEqual({});
    expect(resend.sent).toHaveLength(5);
  });

  it("returns 202 for an invalid address without sending", async () => {
    const response = await startAuth("not an email");
    expect(response.status).toBe(202);
    expect(await response.json()).toEqual({});
    expect(resend.sent).toHaveLength(0);
  });

  it("limits start requests per IPv4 address to twenty an hour", async () => {
    const ip = "203.0.113.77";
    const email = uniqueEmail("ipv4-limit");
    for (let i = 0; i < 20; i++) {
      const response = await startAuth(email, { ip });
      expect(response.status).toBe(202);
    }
    const limited = await startAuth(uniqueEmail("ipv4-limit"), { ip });
    expect(limited.status).toBe(429);
    expect(await errorCode(limited)).toBe("rate_limited");

    const other = await startAuth(uniqueEmail("other-ip"), {
      ip: "203.0.113.78",
    });
    expect(other.status).toBe(202);
  });

  it("groups IPv6 addresses by /64 for the start limit", async () => {
    const email = uniqueEmail("ipv6-limit");
    for (let i = 0; i < 20; i++) {
      const response = await startAuth(email, {
        ip: "2001:db8:abcd:1234::1",
      });
      expect(response.status).toBe(202);
    }
    const sameSubnet = await startAuth(email, {
      ip: "2001:db8:abcd:1234:ffff::9",
    });
    expect(sameSubnet.status).toBe(429);
    expect(await errorCode(sameSubnet)).toBe("rate_limited");

    const otherSubnet = await startAuth(email, {
      ip: "2001:db8:abcd:1235::1",
    });
    expect(otherSubnet.status).toBe(202);
  });
});
