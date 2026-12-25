// Argon2id, so a stored password hash or a wrapped cloud key can be proved to
// belong to the password a scenario used, instead of being masked. Node 22 has
// no Argon2. Checked against hashes the Rust server made (selftest.ts).

const B2_IV = new BigUint64Array([
  0x6a09e667f3bcc908n, 0xbb67ae8584caa73bn, 0x3c6ef372fe94f82bn, 0xa54ff53a5f1d36f1n,
  0x510e527fade682d1n, 0x9b05688c2b3e6c1fn, 0x1f83d9abfb41bd6bn, 0x5be0cd19137e2179n,
]);
const SIGMA = [
  [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15], [14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3],
  [11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4], [7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8],
  [9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13], [2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9],
  [12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11], [13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10],
  [6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5], [10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0],
];
const M64 = (1n << 64n) - 1n;
const rotr = (x: bigint, n: bigint) => ((x >> n) | (x << (64n - n))) & M64;

/** BLAKE2b of any output length up to 64 (Node only offers 64). */
export function blake2b(input: Uint8Array, outLen: number): Buffer {
  const h = [...B2_IV];
  h[0] ^= 0x01010000n ^ BigInt(outLen);
  const blocks = Math.max(1, Math.ceil(input.length / 128));
  for (let b = 0; b < blocks; b += 1) {
    const block = Buffer.alloc(128);
    block.set(input.subarray(b * 128, Math.min(input.length, b * 128 + 128)));
    const last = b === blocks - 1;
    const m = Array.from({ length: 16 }, (_, i) => block.readBigUInt64LE(i * 8));
    const v = [...h, ...B2_IV];
    v[12] ^= BigInt(last ? input.length : (b + 1) * 128);
    if (last) v[14] ^= M64;
    const g = (a: number, c: number, d: number, e: number, x: bigint, y: bigint) => {
      v[a] = (v[a] + v[c] + x) & M64;
      v[e] = rotr(v[e] ^ v[a], 32n);
      v[d] = (v[d] + v[e]) & M64;
      v[c] = rotr(v[c] ^ v[d], 24n);
      v[a] = (v[a] + v[c] + y) & M64;
      v[e] = rotr(v[e] ^ v[a], 16n);
      v[d] = (v[d] + v[e]) & M64;
      v[c] = rotr(v[c] ^ v[d], 63n);
    };
    for (let r = 0; r < 12; r += 1) {
      const s = SIGMA[r % 10];
      g(0, 4, 8, 12, m[s[0]], m[s[1]]); g(1, 5, 9, 13, m[s[2]], m[s[3]]);
      g(2, 6, 10, 14, m[s[4]], m[s[5]]); g(3, 7, 11, 15, m[s[6]], m[s[7]]);
      g(0, 5, 10, 15, m[s[8]], m[s[9]]); g(1, 6, 11, 12, m[s[10]], m[s[11]]);
      g(2, 7, 8, 13, m[s[12]], m[s[13]]); g(3, 4, 9, 14, m[s[14]], m[s[15]]);
    }
    for (let i = 0; i < 8; i += 1) h[i] ^= v[i] ^ v[i + 8];
  }
  const out = Buffer.alloc(64);
  h.forEach((word, i) => out.writeBigUInt64LE(word, i * 8));
  return out.subarray(0, outLen);
}

const le32 = (n: number) => {
  const b = Buffer.alloc(4);
  b.writeUInt32LE(n);
  return b;
};

function hPrime(input: Buffer, outLen: number): Buffer {
  const seeded = Buffer.concat([le32(outLen), input]);
  if (outLen <= 64) return blake2b(seeded, outLen);
  const parts: Buffer[] = [];
  let v = blake2b(seeded, 64);
  let left = outLen;
  while (left > 64) {
    parts.push(Buffer.from(v.subarray(0, 32)));
    left -= 32;
    v = blake2b(v, left > 64 ? 64 : left);
  }
  parts.push(Buffer.from(v));
  return Buffer.concat(parts);
}

// 64-bit words are pairs of 32-bit halves (low, high) in one Uint32Array.
const R = new Uint32Array(256);
const Z = new Uint32Array(256);

function gb(a: number, b: number, c: number, d: number) {
  quarter(a, b, d, 32); quarter(c, d, b, 24); quarter(a, b, d, 16); quarter(c, d, b, 63);
}

/** x += y + 2*lo(x)*lo(y); z = rotr(z ^ x, n). */
function quarter(x: number, y: number, z: number, n: number) {
  const xl = Z[x], xh = Z[x + 1], yl = Z[y], yh = Z[y + 1];
  const a0 = xl & 0xffff, a1 = xl >>> 16, b0 = yl & 0xffff, b1 = yl >>> 16;
  const p00 = Math.imul(a0, b0) >>> 0, p01 = Math.imul(a0, b1) >>> 0, p10 = Math.imul(a1, b0) >>> 0, p11 = Math.imul(a1, b1) >>> 0;
  const mid = (p00 >>> 16) + (p01 & 0xffff) + (p10 & 0xffff);
  const ml = ((p00 & 0xffff) | (mid << 16)) >>> 0;
  const mh = (p11 + (p01 >>> 16) + (p10 >>> 16) + (mid >>> 16)) >>> 0;
  const low = xl + yl + ((ml << 1) >>> 0);
  const rl = low >>> 0;
  const rh = (xh + yh + (((mh << 1) | (ml >>> 31)) >>> 0) + Math.floor(low / 4294967296)) >>> 0;
  Z[x] = rl; Z[x + 1] = rh;
  const l = (Z[z] ^ rl) >>> 0, h = (Z[z + 1] ^ rh) >>> 0;
  if (n === 32) { Z[z] = h; Z[z + 1] = l; }
  else if (n === 63) { Z[z] = (l << 1) | (h >>> 31); Z[z + 1] = (h << 1) | (l >>> 31); }
  else { Z[z] = (l >>> n) | (h << (32 - n)); Z[z + 1] = (h >>> n) | (l << (32 - n)); }
}

function permute(v: number[]) {
  gb(v[0], v[4], v[8], v[12]); gb(v[1], v[5], v[9], v[13]); gb(v[2], v[6], v[10], v[14]); gb(v[3], v[7], v[11], v[15]);
  gb(v[0], v[5], v[10], v[15]); gb(v[1], v[6], v[11], v[12]); gb(v[2], v[7], v[8], v[13]); gb(v[3], v[4], v[9], v[14]);
}
const ROWS = Array.from({ length: 8 }, (_, i) => Array.from({ length: 16 }, (_, k) => (i * 16 + k) * 2));
const COLS = Array.from({ length: 8 }, (_, i) => Array.from({ length: 16 }, (_, k) => ((k >> 1) * 16 + i * 2 + (k & 1)) * 2));

function compress(mem: Uint32Array, prev: number, ref: number, out: number, xor: boolean) {
  for (let i = 0; i < 256; i += 1) R[i] = Z[i] = mem[prev + i] ^ mem[ref + i];
  for (const row of ROWS) permute(row);
  for (const col of COLS) permute(col);
  for (let i = 0; i < 256; i += 1) mem[out + i] = (xor ? mem[out + i] : 0) ^ R[i] ^ Z[i];
}

/** Argon2id version 0x13 with one lane (all this app uses). */
export function argon2id(password: Buffer, salt: Buffer, m: number, t: number, p: number, outLen: number): Buffer {
  if (p !== 1) throw new Error("only one lane is supported");
  const h0 = blake2b(Buffer.concat([
    le32(p), le32(outLen), le32(m), le32(t), le32(0x13), le32(2),
    le32(password.length), password, le32(salt.length), salt, le32(0), le32(0),
  ]), 64);
  const lane = 4 * Math.floor(m / 4);
  const segment = lane / 4;
  // Three scratch blocks after the memory: zero, address input, addresses.
  const mem = new Uint32Array((lane + 3) * 256);
  const [zero, input, address] = [lane * 256, (lane + 1) * 256, (lane + 2) * 256];
  for (let i = 0; i < 2; i += 1) {
    const block = hPrime(Buffer.concat([h0, le32(i), le32(0)]), 1024);
    for (let k = 0; k < 256; k += 1) mem[i * 256 + k] = block.readUInt32LE(k * 4);
  }
  for (let pass = 0; pass < t; pass += 1) {
    for (let slice = 0; slice < 4; slice += 1) {
      const independent = pass === 0 && slice < 2;
      if (independent) {
        mem.fill(0, input, input + 256);
        mem[input] = pass; mem[input + 4] = slice; mem[input + 6] = lane; mem[input + 8] = t; mem[input + 10] = 2;
      }
      const next = () => {
        mem[input + 12] += 1;
        compress(mem, zero, input, address, false);
        compress(mem, zero, address, address, false);
      };
      const first = pass === 0 && slice === 0 ? 2 : 0;
      if (independent && first) next();
      for (let i = first; i < segment; i += 1) {
        const at = slice * segment + i;
        const prev = (at === 0 ? lane - 1 : at - 1) * 256;
        if (independent && i % 128 === 0) next();
        const j1 = independent ? mem[address + (i % 128) * 2] : mem[prev];
        const area = pass === 0 ? at - 1 : lane - segment + i - 1;
        const x = Number((BigInt(j1) * BigInt(j1)) >> 32n);
        const relative = area - 1 - Math.floor((area * x) / 4294967296);
        const start = pass === 0 || slice === 3 ? 0 : (slice + 1) * segment;
        compress(mem, prev, ((start + relative) % lane) * 256, at * 256, pass > 0);
      }
    }
  }
  const final = Buffer.alloc(1024);
  for (let k = 0; k < 256; k += 1) final.writeUInt32LE(mem[(lane - 1) * 256 + k], k * 4);
  return hPrime(final, outLen);
}

export interface PhcHash {
  params: string;
  m: number;
  t: number;
  p: number;
  salt: Buffer;
  hash: Buffer;
}

export function parsePhc(text: string): PhcHash | null {
  const match = /^(\$argon2id\$v=19\$m=(\d+),t=(\d+),p=(\d+))\$([A-Za-z0-9+/]+)\$([A-Za-z0-9+/]+)$/.exec(text);
  if (!match) return null;
  return {
    params: match[1], m: Number(match[2]), t: Number(match[3]), p: Number(match[4]),
    salt: Buffer.from(match[5], "base64"), hash: Buffer.from(match[6], "base64"),
  };
}

const verified = new Map<string, boolean>();

export function verifyPhc(text: string, password: string): boolean {
  const key = `${text}\0${password}`;
  const known = verified.get(key);
  if (known !== undefined) return known;
  const parsed = parsePhc(text);
  // A hash with absurd parameters is a difference already; do not run it.
  const ok = !!parsed && parsed.p === 1 && parsed.m >= 8 && parsed.m <= 65536 && parsed.t <= 4 && parsed.hash.length >= 4 &&
    argon2id(Buffer.from(password), parsed.salt, parsed.m, parsed.t, parsed.p, parsed.hash.length).equals(parsed.hash);
  verified.set(key, ok);
  return ok;
}
