import type { ImpoClient } from "./api/client";

export class OwnerClients {
  private readonly kept = new Map<string, ImpoClient>();

  constructor(private readonly api: ImpoClient, private readonly limit = 4) {}

  get(owner?: string): ImpoClient {
    const key = owner?.toLowerCase() ?? "";
    const found = this.kept.get(key);
    this.kept.delete(key);
    const client = found && !found.controller.signal.aborted ? found : this.api.forOwner(owner);
    this.kept.set(key, client);
    for (const [other, old] of this.kept) {
      if (this.kept.size <= this.limit) break;
      if (other === key) continue;
      old.close();
      this.kept.delete(other);
    }
    return client;
  }

  drop(owner: string) {
    const key = owner.toLowerCase();
    this.kept.get(key)?.close();
    this.kept.delete(key);
  }

  close() {
    for (const client of this.kept.values()) client.close();
    this.kept.clear();
  }
}
