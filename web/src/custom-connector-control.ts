import type { ImpoClient } from './api/client';
import type { Connector } from './api/types';

/** A failed probe can advance the server revision. Recover it without repeating the command. */
export async function testSavedCustomConnector(api: Pick<ImpoClient, 'get' | 'mutate'>, id: string, revision: number | undefined): Promise<{ connector?: Connector; error?: unknown }> {
  const base = `/connectors/custom/${id}`;
  try {
    return await api.mutate<{ connector: Connector }>(`${base}/test`, { expectedRevision: revision });
  } catch (error) {
    try { return { connector: await api.get<Connector>(base), error }; }
    catch { return { error }; }
  }
}
