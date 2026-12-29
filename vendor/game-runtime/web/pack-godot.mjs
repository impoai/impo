// Writes the compressed engine that the Web players download. Run it before a Web build: node pack-godot.mjs <godot folder> <output file>
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { gunzipSync, gzipSync } from 'node:zlib';

const [folder, output] = process.argv.slice(2);
const { files } = JSON.parse(readFileSync(join(folder, 'SOURCE.json'), 'utf8'));
const digest = (bytes) => createHash('sha256').update(bytes).digest('hex');
const same = () => { try { return digest(gunzipSync(readFileSync(output))) === files['godot.wasm']; } catch { return false; } };
if (!existsSync(output) || !same()) {
  const wasm = readFileSync(join(folder, 'godot.wasm'));
  if (digest(wasm) !== files['godot.wasm']) throw Error('godot.wasm differs from SOURCE.json');
  mkdirSync(dirname(output), { recursive: true });
  writeFileSync(output, gzipSync(wasm, { level: 9 }));
}
