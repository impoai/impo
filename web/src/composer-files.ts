import type { SetStateAction } from "react";
import type { Attachment } from "./attachments";

const none: Attachment[] = [];
const kept = new Map<string, Attachment[]>();
const listeners = new Set<() => void>();

export const composerFiles = {
  get(key: string): Attachment[] {
    return kept.get(key) ?? none;
  },
  set(key: string, next: SetStateAction<Attachment[]>) {
    const current = composerFiles.get(key);
    const value = typeof next === "function" ? next(current) : next;
    if (value === current) return;
    if (value.length) kept.set(key, value);
    else kept.delete(key);
    for (const listener of listeners) listener();
  },
  subscribe(listener: () => void) {
    listeners.add(listener);
    return () => { listeners.delete(listener); };
  },
};
