// Reads back the QR codes the Settings page draws as an SVG path, so a code
// that holds a random value can be checked for what it says instead of being
// masked. No error correction: a drawn code has no damage, so every codeword,
// parity included, must be right.

const EC_CODEWORDS_PER_BLOCK: Record<string, number[]> = {
  L: [7, 10, 15, 20, 26, 18, 20, 24, 30, 18],
  M: [10, 16, 26, 18, 24, 16, 18, 22, 22, 26],
  Q: [13, 22, 18, 26, 18, 24, 18, 22, 20, 24],
  H: [17, 28, 22, 16, 22, 28, 26, 26, 24, 28],
};
const EC_BLOCKS: Record<string, number[]> = {
  L: [1, 1, 1, 1, 1, 2, 2, 2, 2, 4],
  M: [1, 1, 1, 2, 2, 4, 4, 4, 5, 5],
  Q: [1, 1, 2, 2, 4, 4, 6, 6, 8, 8],
  H: [1, 1, 2, 4, 4, 4, 5, 6, 8, 8],
};
const ALIGN = [[], [18], [22], [26], [30], [34], [22, 38], [24, 42], [26, 46], [28, 50]];
const MASKS: ((x: number, y: number) => boolean)[] = [
  (x, y) => (x + y) % 2 === 0, (_x, y) => y % 2 === 0, (x) => x % 3 === 0, (x, y) => (x + y) % 3 === 0,
  (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0, (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0, (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
];

const EXP = new Uint8Array(512);
const LOG = new Uint8Array(256);
for (let i = 0, x = 1; i < 255; i += 1) {
  EXP[i] = EXP[i + 255] = x;
  LOG[x] = i;
  x = x & 128 ? (x << 1) ^ 0x11d : x << 1;
}

function parity(data: number[], count: number): number[] {
  let gen = [1];
  for (let i = 0; i < count; i += 1) {
    const next = new Array(gen.length + 1).fill(0);
    gen.forEach((g, k) => {
      next[k] ^= g;
      if (g) next[k + 1] ^= EXP[LOG[g] + i];
    });
    gen = next;
  }
  const rest = [...data, ...new Array(count).fill(0)];
  for (let i = 0; i < data.length; i += 1) {
    const factor = rest[i];
    if (factor) gen.forEach((g, k) => { if (g) rest[i + k] ^= EXP[LOG[g] + LOG[factor]]; });
  }
  return rest.slice(data.length);
}

export interface QrContent {
  text: string;
  version: number;
  level: string;
  mask: number;
}

/** Decodes "M{x} {y}h1v1h-1z…" with a four-module quiet zone. Throws on any
 * module that a correct encoder would not have drawn. */
export function decodeQrPath(path: string): QrContent {
  if (!/^(M\d+ \d+h1v1h-1z)+$/.test(path)) throw new Error("unexpected path syntax");
  const dark = new Set<string>();
  let size = 0;
  let previous = -1;
  for (const match of path.matchAll(/M(\d+) (\d+)/g)) {
    const [x, y] = [Number(match[1]) - 4, Number(match[2]) - 4];
    size = Math.max(size, x + 1, y + 1);
    if (y * 1000 + x <= previous) throw new Error("modules out of order");
    previous = y * 1000 + x;
    dark.add(`${x},${y}`);
  }
  const at = (x: number, y: number) => dark.has(`${x},${y}`);
  const version = (size - 17) / 4;
  if (!Number.isInteger(version) || version < 1 || version > 10) throw new Error(`size ${size} is no QR code`);
  const reserved = Array.from({ length: size }, () => new Array(size).fill(false));
  const expect = (x: number, y: number, value: boolean, what: string) => {
    if (x < 0 || y < 0 || x >= size || y >= size) return;
    reserved[y][x] = true;
    if (at(x, y) !== value) throw new Error(`wrong ${what} module at ${x},${y}`);
  };
  for (const [ox, oy] of [[0, 0], [size - 7, 0], [0, size - 7]]) {
    for (let y = -1; y < 8; y += 1) {
      for (let x = -1; x < 8; x += 1) {
        const ring = Math.max(Math.abs(x - 3), Math.abs(y - 3));
        expect(ox + x, oy + y, ring !== 2 && ring < 4, "finder");
      }
    }
  }
  const centres = version === 1 ? [] : [6, ...ALIGN[version - 1]];
  for (const cy of centres) {
    for (const cx of centres) {
      if (reserved[cy][cx]) continue;
      for (let y = -2; y <= 2; y += 1) {
        for (let x = -2; x <= 2; x += 1) expect(cx + x, cy + y, Math.max(Math.abs(x), Math.abs(y)) !== 1, "alignment");
      }
    }
  }
  for (let i = 8; i < size - 8; i += 1) {
    expect(i, 6, i % 2 === 0, "timing");
    expect(6, i, i % 2 === 0, "timing");
  }
  expect(8, size - 8, true, "dark");
  const formatA: [number, number][] = [];
  const formatB: [number, number][] = [];
  for (let i = 0; i < 15; i += 1) {
    formatA.push(i < 6 ? [8, i] : i < 8 ? [8, i + 1] : i === 8 ? [7, 8] : [14 - i, 8]);
    formatB.push(i < 8 ? [size - 1 - i, 8] : [8, size - 15 + i]);
  }
  const readBits = (cells: [number, number][]) => cells.reduce((n, [x, y], i) => n | (Number(at(x, y)) << i), 0);
  const format = readBits(formatA);
  if (format !== readBits(formatB)) throw new Error("the two format copies differ");
  for (const [x, y] of [...formatA, ...formatB]) reserved[y][x] = true;
  const info = (format ^ 0x5412) >> 10;
  let rest = info << 10;
  for (let i = 14; i >= 10; i -= 1) if (rest & (1 << i)) rest ^= 0x537 << (i - 10);
  if (((info << 10) | rest) !== (format ^ 0x5412)) throw new Error("bad format information");
  const level = ["M", "L", "H", "Q"][info >> 3];
  const mask = info & 7;
  if (version >= 7) {
    for (let i = 0; i < 18; i += 1) {
      const [a, b] = [size - 11 + (i % 3), Math.floor(i / 3)];
      reserved[b][a] = reserved[a][b] = true;
      if (at(a, b) !== at(b, a)) throw new Error("the two version copies differ");
    }
  }
  const bits: number[] = [];
  for (let right = size - 1, up = true; right > 0; right -= 2, up = !up) {
    if (right === 6) right = 5;
    for (let i = 0; i < size; i += 1) {
      const y = up ? size - 1 - i : i;
      for (const x of [right, right - 1]) {
        if (!reserved[y][x]) bits.push(Number(at(x, y) !== MASKS[mask](x, y)));
      }
    }
  }
  const words = Array.from({ length: Math.floor(bits.length / 8) }, (_, i) => Number.parseInt(bits.slice(i * 8, i * 8 + 8).join(""), 2));
  const blocks = EC_BLOCKS[level][version - 1];
  const ec = EC_CODEWORDS_PER_BLOCK[level][version - 1];
  const dataTotal = words.length - blocks * ec;
  const short = Math.floor(dataTotal / blocks);
  const longFrom = blocks - (dataTotal % blocks);
  const data: number[][] = Array.from({ length: blocks }, () => []);
  let next = 0;
  for (let i = 0; i <= short; i += 1) {
    for (let b = 0; b < blocks; b += 1) if (i < short || b >= longFrom) data[b].push(words[next++]);
  }
  const check: number[][] = Array.from({ length: blocks }, () => []);
  for (let i = 0; i < ec; i += 1) for (let b = 0; b < blocks; b += 1) check[b].push(words[next++]);
  data.forEach((block, b) => {
    if (parity(block, ec).join() !== check[b].join()) throw new Error(`wrong error-correction words in block ${b}`);
  });
  const stream = data.flat().map((w) => w.toString(2).padStart(8, "0")).join("");
  let offset = 0;
  const take = (n: number) => Number.parseInt(stream.slice(offset, (offset += n)), 2);
  const out: number[] = [];
  const alnum = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";
  while (offset + 4 <= stream.length) {
    const mode = take(4);
    if (mode === 0) break;
    if (mode === 4) {
      for (let n = take(version < 10 ? 8 : 16); n > 0; n -= 1) out.push(take(8));
    } else if (mode === 2) {
      let n = take(version < 10 ? 9 : 11);
      for (; n > 1; n -= 2) {
        const pair = take(11);
        out.push(alnum.charCodeAt(Math.floor(pair / 45)), alnum.charCodeAt(pair % 45));
      }
      if (n) out.push(alnum.charCodeAt(take(6)));
    } else if (mode === 1) {
      let n = take(version < 10 ? 10 : 12);
      for (; n > 0; n -= 3) out.push(...Buffer.from(String(take(n >= 3 ? 10 : n === 2 ? 7 : 4)).padStart(Math.min(n, 3), "0")));
    } else throw new Error(`unknown mode ${mode}`);
  }
  return { text: Buffer.from(out).toString("utf8"), version, level, mask };
}
