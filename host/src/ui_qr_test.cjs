const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");

const html = fs.readFileSync(require("node:path").join(__dirname, "ui.html"), "utf8");
const encoder = html.match(/<script id="qr-encoder">([\s\S]*?)<\/script>/)[1];
const encode = vm.runInNewContext(encoder + "\nencodeQr", { TextEncoder });

// Read level-L format information and codewords from the final matrix,
// independently of the encoder's function-module map and Reed–Solomon code.
const formats = [0x77c4, 0x72f3, 0x7daa, 0x789d, 0x662f, 0x6318, 0x6c41, 0x6976];
const masks = [
  (r, c) => (r + c) % 2,
  (r) => r % 2,
  (_, c) => c % 3,
  (r, c) => (r + c) % 3,
  (r, c) => ((r >> 1) + Math.floor(c / 3)) % 2,
  (r, c) => r * c % 2 + r * c % 3,
  (r, c) => (r * c % 2 + r * c % 3) % 2,
  (r, c) => ((r + c) % 2 + r * c % 3) % 2,
];
const exp = [1];
for (let i = 1; i < 255; i++) {
  const next = exp[i - 1] * 2;
  exp.push(next >= 256 ? next ^ 285 : next);
}

function decode(matrix, version) {
  const size = 17 + 4 * version;
  assert.equal(matrix.length, size);
  assert(matrix.every((row) => row.length === size && row.every((bit) => bit === 0 || bit === 1)));
  const topFormat = [...matrix[8].slice(0, 6), ...matrix[8].slice(7, 9),
    matrix[7][8], ...Array.from({ length: 6 }, (_, i) => matrix[5 - i][8])];
  const otherFormat = [...Array.from({ length: 7 }, (_, i) => matrix[size - 1 - i][8]),
    ...matrix[8].slice(size - 8)];
  const mask = formats.indexOf(parseInt(topFormat.join(""), 2));
  assert(mask >= 0);
  assert.equal(parseInt(otherFormat.join(""), 2), formats[mask]);
  assert.equal(matrix[size - 8][8], 1);

  for (const [row, col] of [[0, 0], [0, size - 7], [size - 7, 0]]) {
    const finder = ["1111111", "1000001", "1011101", "1011101", "1011101", "1000001", "1111111"];
    finder.forEach((line, i) => assert.equal(matrix[row + i].slice(col, col + 7).join(""), line));
  }
  if (version > 1) {
    const alignment = ["11111", "10001", "10101", "10001", "11111"];
    alignment.forEach((line, i) => assert.equal(matrix[size - 9 + i].slice(size - 9, size - 4).join(""), line));
  }

  const bits = [];
  let upward = true;
  for (let col = size - 1; col > 0; col -= 2, upward = !upward) {
    if (col === 6) col--;
    for (let i = 0; i < size; i++) {
      const row = upward ? size - 1 - i : i;
      for (const c of [col, col - 1]) {
        const finder = (row <= 8 && (c <= 8 || c >= size - 8)) || (row >= size - 8 && c <= 8);
        const alignment = version > 1 && row >= size - 9 && row <= size - 5 && c >= size - 9 && c <= size - 5;
        if (finder || alignment || row === 6 || c === 6) continue;
        bits.push(matrix[row][c] ^ Number(masks[mask](row, c) === 0));
      }
    }
  }
  assert.equal(bits.length, [208, 359, 567, 807, 1079, 1383][version - 1]);
  const words = [];
  for (let i = 0; i + 8 <= bits.length; i += 8) words.push(parseInt(bits.slice(i, i + 8).join(""), 2));
  assert(bits.slice(words.length * 8).every((bit) => bit === 0));

  const eccWords = [7, 10, 15, 20, 26, 18][version - 1];
  const blocks = version === 6 ? 2 : 1;
  const data = [];
  for (let block = 0; block < blocks; block++) {
    const chunk = words.filter((_, i) => i % blocks === block);
    for (let root = 0; root < eccWords; root++) {
      let syndrome = 0;
      for (const word of chunk) {
        syndrome = word ^ (syndrome === 0 ? 0 : exp[(exp.indexOf(syndrome) + root) % 255]);
      }
      assert.equal(syndrome, 0, "Reed–Solomon syndrome");
    }
    data.push(...chunk.slice(0, -eccWords));
  }
  const dataBits = data.map((byte) => byte.toString(2).padStart(8, "0")).join("");
  assert.equal(dataBits.slice(0, 4), "0100");
  const length = parseInt(dataBits.slice(4, 12), 2);
  const payload = [];
  for (let i = 0; i < length; i++) payload.push(parseInt(dataBits.slice(12 + i * 8, 20 + i * 8), 2));
  assert.equal(dataBits.slice(12 + length * 8, 16 + length * 8), "0000");
  return Buffer.from(payload).toString("utf8");
}

for (const [index, capacity] of [17, 32, 53, 78, 106, 134].entries()) {
  const payload = "A".repeat(capacity);
  assert.equal(decode(encode(payload), index + 1), payload);
}
const pairing = "controller://connect?h=192.168.1.42,172.16.0.2&p=29870&n=Mani%20PC";
assert.equal(decode(encode(pairing), 4), pairing);
assert.throws(() => encode("A".repeat(135)), { name: "RangeError" });
