import { execFileSync } from 'node:child_process';
import { mkdir, readdir, copyFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';

const [simulator, media] = process.argv.slice(2);
if (!simulator || !/^[a-f0-9-]{36}$/i.test(simulator) || !media || process.argv.length !== 4) {
  throw new Error('Usage: node scripts/client/stage-photo-recap-fixture.mjs <simulator-UDID> <JPEG-directory>');
}
const root = execFileSync('xcrun', ['simctl', 'get_app_container', simulator, 'ai.impo', 'data'], { encoding: 'utf8' }).trim();
const target = join(root, 'Library/Caches/PhotoRecapFixture');
const names = (await readdir(resolve(media))).filter(name => /^[a-z-]+\.jpg$/.test(name));
const required = ['ramen', 'sushi', 'dog', 'coffee', 'camping', 'mountain', 'concert', 'stadium', 'tennis'];
const missing = required.filter(name => !names.includes(name + '.jpg'));
if (missing.length) throw new Error(`Missing DEBUG fixture JPEGs: ${missing.join(', ')}`);
await mkdir(target, { recursive: true });
for (const name of names) await copyFile(join(resolve(media), name), join(target, name));
console.log(`Staged ${names.length} DEBUG fixture images. No Photos library access is needed.`);
