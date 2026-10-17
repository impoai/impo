export const apiBase = "/api/v1/developers";
export type DeveloperProfile = {
  kind: "individual" | "company";
  name: string;
  contactEmail: string;
  website: string;
  purpose: string;
};

export type DeveloperKey = {
  id: string;
  name: string;
  prefix: string;
  createdAt: string;
  lastUsedAt: string | null;
  revokedAt: string | null;
};
export type Connection = {
  id: string;
  name: string;
  decision: "pending" | "approved" | "denied" | "revoked";
  createdAt: string;
  expiresAt: string;
  credentialsIssuedAt: string | null;
  gadgetName?: string;
};
/** A gadget's keys, connections and recent activity (Keys & connections tab). */
export type GadgetAccess = {
  keys: DeveloperKey[];
  connections: Connection[];
  activity: { id: string; action: string; label: string; createdAt: string }[];
};
export type Consent = {
  gadget: { name: string; description: string };
  name: string;
  decision: Connection["decision"];
  expiresAt: string;
};
export type RequestAPI = <T>(
  path: string,
  method?: string,
  body?: unknown,
  signal?: AbortSignal,
) => Promise<T>;

/** Carries the API's error code so a form can place the error on its field. */
export class APIError extends Error {
  constructor(
    message: string,
    readonly code?: string,
  ) {
    super(message);
  }
}

export function client(getToken: () => Promise<string | null>): RequestAPI {
  return async <T>(
    path: string,
    method = "GET",
    body?: unknown,
    signal?: AbortSignal,
  ): Promise<T> => {
    const token = await getToken();
    if (!token) throw new Error("Sign in to continue.");
    const response = await fetch(`${apiBase}${path}`, {
      method,
      signal,
      cache: "no-store",
      redirect: "error",
      headers: {
        Authorization: `Bearer ${token}`,
        ...(body === undefined ? {} : { "Content-Type": "application/json" }),
      },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    const value = await response.json().catch(() => null);
    if (!response.ok)
      throw new APIError(
        value?.error?.message ||
          "Could not complete this request. Please try again.",
        value?.error?.code,
      );
    return value as T;
  };
}
