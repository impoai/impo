import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile, access, rm } from 'node:fs/promises';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

// Reviewed release, not the moving default branch. Binary dependencies stay untracked.
const directory = fileURLToPath(new URL('../../.local/vendor/agenui-sdk/', import.meta.url));
const version = '1.7.0-impo.1';
const assets = {
  ios: ['zip', '84a35b592c885439a772fb0398c596fe471369040ee2c3673e47a9d112323f6b'],
  android: ['aar', '5c8d7087fc17d97754990009c39ef94a16bb223a06c8465cd99aeab5db915782'],
};
const platform = process.argv[2];
if (platform && !Object.hasOwn(assets, platform)) throw new Error('Usage: npm run setup:agenui -- [ios|android]');
await mkdir(directory, { recursive: true });
for (const [target, [extension, digest]] of Object.entries(assets)) {
  if (platform && target !== platform) continue;
  const name = `AGenUI-${version}-${target}.${extension}`, path = join(directory, name);
  let bytes = await readFile(path).catch(() => undefined);
  if (!bytes || createHash('sha256').update(bytes).digest('hex') !== digest) {
    const response = await fetch(`https://github.com/impoai/AGenUI/releases/download/impo-v1.7.0.1/${name}`, { signal: AbortSignal.timeout(120_000) });
    if (!response.ok) throw new Error(`Cannot download ${name}: ${response.status}`);
    bytes = Buffer.from(await response.arrayBuffer());
    if (createHash('sha256').update(bytes).digest('hex') !== digest) throw new Error(`Checksum mismatch: ${name}`);
    await writeFile(path, bytes);
  }
  if (target === 'ios') {
    const destination = fileURLToPath(new URL('../../ios/Vendor/AGenUI/', import.meta.url));
    const present = await access(join(destination, 'AGenUI.xcframework/Info.plist')).then(() => true, () => false);
    const installed = await readFile(join(destination, '.version'), 'utf8').catch(() => '');
    if (!present || installed !== `${version}\n${digest}`) {
      await rm(destination, { recursive: true, force: true });
      await mkdir(destination, { recursive: true });
      execFileSync('unzip', ['-qo', path, '-d', destination]);
      await writeFile(join(destination, '.version'), `${version}\n${digest}`);
    }
  }
  console.log(`AGenUI ${version} ${target}: verified`);
}
