import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { access, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

// The Android SDK of the on-device photo models (contracts/photo-intelligence.md): a Maven file repository with
// com.photolife:photointelligence (release builds) and com.photolife:photointelligence-debug (debug builds), from
// the release android-sdk-v<version> of the private repository impoai/photo-life (tools/android/publish-sdk.sh).
// Binary dependencies stay untracked: the zip and its repository live in .local/vendor, which settings.gradle.kts reads.
const directory = fileURLToPath(new URL('../../.local/vendor/photo-intelligence-android/', import.meta.url));
const version = '0.1.1';
const digest = '7a061dbb8d5ce3c51fa916dc3f5a7a13ac740f884133f4a72fa8856b7fc1fb43';
const name = `photointelligence-android-${version}.zip`;
const zip = join(directory, name);
const repository = join(directory, 'repository');

await mkdir(directory, { recursive: true });
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
let bytes = await readFile(zip).catch(() => undefined);
if (!bytes || sha256(bytes) !== digest) {
  // A private release: gh signs the download in with the developer's GitHub login.
  execFileSync('gh', ['release', 'download', `android-sdk-v${version}`, '-R', 'impoai/photo-life', '-p', name, '-D', directory, '--clobber'], { stdio: 'inherit' });
  bytes = await readFile(zip);
  if (sha256(bytes) !== digest) throw new Error(`Checksum mismatch: ${name}`);
}
const installed = await readFile(join(repository, '.version'), 'utf8').catch(() => '');
const present = await access(join(repository, 'com/photolife/photointelligence', version)).then(() => true, () => false);
if (!present || installed !== `${version}\n${digest}`) {
  await rm(repository, { recursive: true, force: true });
  await mkdir(repository, { recursive: true });
  execFileSync('unzip', ['-qo', zip, '-d', repository]);
  await writeFile(join(repository, '.version'), `${version}\n${digest}`);
}
console.log(`PhotoIntelligence Android ${version}: verified`);
