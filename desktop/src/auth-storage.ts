import { app, safeStorage } from 'electron';
import { join } from 'node:path';
import type { TokenStorage } from '@clerk/electron';
import { readJSON, saveJSON } from './storage';

/** Clerk client tokens use OS encryption. API session tokens remain memory-only. */
export function authStorage(): TokenStorage {
  let memory: string | null = null;
  const path = () => join(app.getPath('userData'), 'clerk-client.json');
  const allowed = (key: string) => { if (key !== '__clerk_client_jwt') throw new Error('Unsupported authentication key'); };
  const encrypted = () => safeStorage.isEncryptionAvailable() && (process.platform !== 'linux' || safeStorage.getSelectedStorageBackend() !== 'basic_text');
  return {
    getItem: async key => {
      allowed(key); await app.whenReady();
      if (memory) return memory;
      if (!encrypted()) return null;
      try {
        const saved = readJSON<{ ciphertext?: string }>(path());
        if (!saved?.ciphertext) return null;
        return memory = safeStorage.decryptString(Buffer.from(saved.ciphertext, 'base64'));
      } catch { return null; }
    },
    setItem: async (key, value) => {
      allowed(key); if (typeof value !== 'string' || value.length > 32768) throw new Error('Invalid authentication token');
      await app.whenReady(); memory = value;
      if (encrypted()) saveJSON(path(), { ciphertext: safeStorage.encryptString(value).toString('base64') });
    },
    removeItem: async key => { allowed(key); memory = null; saveJSON(path(), {}); },
  };
}
