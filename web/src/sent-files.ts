export const sentFilesLimitBytes = 64 * 1024 * 1024;

const files = new Map<string, Blob>();
let total = 0;
const key = (account: string, fileId: string) => `${account}\n${fileId}`;

export function keepSentFile(account: string, fileId: string, blob: Blob) {
  const id = key(account, fileId);
  const previous = files.get(id);
  if (previous) {
    files.delete(id);
    total -= previous.size;
  }
  if (!blob.size || blob.size > sentFilesLimitBytes) return;
  files.set(id, blob);
  total += blob.size;
  for (const [oldest, value] of files) {
    if (total <= sentFilesLimitBytes) break;
    files.delete(oldest);
    total -= value.size;
  }
}

export function sentFile(account: string, fileId: string): Blob | undefined {
  const id = key(account, fileId);
  const blob = files.get(id);
  if (blob) {
    files.delete(id);
    files.set(id, blob);
  }
  return blob;
}

export function forgetSentFiles() {
  files.clear();
  total = 0;
}

export function forgetSentFile(account: string, fileId: string) {
  const id = key(account, fileId);
  const file = files.get(id);
  if (file) total -= file.size;
  files.delete(id);
}
