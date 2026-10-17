import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile, access } from 'node:fs/promises';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

// Reviewed release, not the moving default branch. Binary dependencies stay untracked.
const directory = fileURLToPath(new URL('../../.local/vendor/agenui-sdk/', import.meta.url));
const version = '1.6.0';
const assets = {
  ios: ['zip', 'ab7d952002e43213715339080369b1bdb68f3d5afde61a02c697328b86623ded'],
  android: ['aar', '8a1a04809f806474b4a77d710de0112b35ed706c8fb079ab1efcfa5fe3e24b28'],
};
const platform = process.argv[2];
if (platform && !Object.hasOwn(assets, platform)) throw new Error('Usage: npm run setup:agenui -- [ios|android]');
await mkdir(directory, { recursive: true });
for (const [target, [extension, digest]] of Object.entries(assets)) {
  if (platform && target !== platform) continue;
  const name = `AGenUI-${version}-${target}.${extension}`, path = join(directory, name);
  let bytes = await readFile(path).catch(() => undefined);
  if (!bytes || createHash('sha256').update(bytes).digest('hex') !== digest) {
    const response = await fetch(`https://github.com/AGenUI/AGenUI/releases/download/AGenUI-${version}/${name}`, { signal: AbortSignal.timeout(120_000) });
    if (!response.ok) throw new Error(`Cannot download ${name}: ${response.status}`);
    bytes = Buffer.from(await response.arrayBuffer());
    if (createHash('sha256').update(bytes).digest('hex') !== digest) throw new Error(`Checksum mismatch: ${name}`);
    await writeFile(path, bytes);
  }
  if (target === 'ios') {
    const destination = fileURLToPath(new URL('../../ios/Vendor/AGenUI/', import.meta.url));
    const present = await access(join(destination, 'AGenUI.xcframework/Info.plist')).then(() => true, () => false);
    if (!present) { await mkdir(destination, { recursive: true }); execFileSync('unzip', ['-qo', path, '-d', destination]); }
  }
  console.log(`AGenUI ${version} ${target}: verified`);
}
