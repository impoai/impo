import { t } from "./language";
import { constants } from 'node:fs';
import { open, readdir, realpath, stat } from 'node:fs/promises';
import { isAbsolute, relative, dirname, basename, join, sep } from 'node:path';
import { spawn } from 'node:child_process';

export async function scopedPath(path: string, roots: string[], create = false, privateFolder?: string): Promise<string> {
  if (!isAbsolute(path)) throw new Error(t("desktop.files.chooseAbsolutePathWithinAllowed"));
  const resolved = create ? join(await realpath(dirname(path)), basename(path)) : await realpath(path);
  if (privateFolder) {
    const folder = await realpath(privateFolder).catch(() => privateFolder);
    const rel = relative(folder, resolved);
    if (rel === '' || (!isAbsolute(rel) && rel !== '..' && !rel.startsWith(`..${sep}`)))
      throw new Error(t('desktop.files.thisPathOutsideChosenFolders'));
  }
  const allowed = await Promise.all(roots.map(root => realpath(root)));
  if (!allowed.some(root => { const child = relative(root, resolved); return child === '' || (!isAbsolute(child) && child !== '..' && !child.startsWith(`..${sep}`)); })) throw new Error(t("desktop.files.thisPathOutsideChosenFolders"));
  return resolved;
}
export async function readLocal(input: Record<string, unknown>, roots: string[], privateFolder?: string) {
  if (input.action === 'roots') return { roots };
  const path = await scopedPath(String(input.path), roots, false, privateFolder);
  if (input.action === 'list') {
    const entries = await readdir(path, { withFileTypes: true });
    return { path, entries: entries.slice(0, 200).map(e => ({ name: e.name, kind: e.isDirectory() ? 'directory' : e.isSymbolicLink() ? 'symlink' : 'file' })), truncated: entries.length > 200 };
  }
  const handle = await open(path, constants.O_RDONLY | (constants.O_NOFOLLOW || 0));
  try {
    const info = await handle.stat();
    if (!info.isFile()) throw new Error(t("desktop.files.onlyRegularTextFilesCan"));
    const bytes = Buffer.alloc(12000), { bytesRead } = await handle.read(bytes, 0, bytes.length, 0);
    const text = bytes.subarray(0, bytesRead).toString('utf8');
    if (text.includes('\0') || text.includes('\uFFFD')) throw new Error(t("desktop.files.thisFileNotSupportedUtf"));
    return { path, text, truncated: info.size > bytesRead };
  } finally { await handle.close(); }
}
export async function writeLocal(path: string, content: string, roots: string[], privateFolder?: string) {
  const resolved = await scopedPath(path, roots, true, privateFolder);
  const file = await open(resolved, 'wx', 0o600);
  try { await file.writeFile(content, 'utf8'); await file.sync(); } finally { await file.close(); }
  return { path: resolved, created: true };
}
/** Commands require exact local approval. cwd scoping is not a shell sandbox. */
export async function runCommand(command: string, cwd: string, roots: string[], signal: AbortSignal) {
  cwd = await scopedPath(cwd, roots);
  if (!(await stat(cwd)).isDirectory()) throw new Error(t("desktop.files.commandFolderNotDirectory"));
  signal.throwIfAborted();
  const env: NodeJS.ProcessEnv = {};
  for (const key of ['PATH', 'HOME', 'USER', 'TMPDIR', 'TEMP', 'TMP', 'SystemRoot', 'WINDIR', 'LANG']) if (process.env[key]) env[key] = process.env[key];
  return await new Promise<{ stdout: string; stderr: string; exitCode: number | null; stopped: boolean }>((resolve, reject) => {
    const child = spawn(process.platform === 'win32' ? 'cmd.exe' : '/bin/sh', process.platform === 'win32' ? ['/d', '/s', '/c', command] : ['-c', command], { cwd, env, detached: process.platform !== 'win32', stdio: ['ignore', 'pipe', 'pipe'] });
    let stdout = '', stderr = '', stopped = false;
    const stop = () => {
      stopped = true;
      if (child.pid) {
        if (process.platform === 'win32') spawn('taskkill', ['/PID', String(child.pid), '/T', '/F'], { stdio: 'ignore' });
        else try { process.kill(-child.pid, 'SIGKILL'); } catch { /* Already exited. */ }
      }
    };
    const timer = setTimeout(stop, 30000);
    signal.addEventListener('abort', stop, { once: true });
    child.stdout.on('data', data => { stdout = (stdout + data.toString()).slice(0, 8000); });
    child.stderr.on('data', data => { stderr = (stderr + data.toString()).slice(0, 4000); });
    const cleanup = () => { clearTimeout(timer); signal.removeEventListener('abort', stop); };
    child.once('error', e => { cleanup(); reject(e); });
    child.once('close', exitCode => { cleanup(); resolve({ stdout, stderr, exitCode, stopped }); });
    if (signal.aborted) stop();
  });
}
