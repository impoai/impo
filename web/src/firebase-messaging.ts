import type { FirebaseWebConfig } from "./push-logic";

const APP_NAME = "impo-push";

async function messaging(config: FirebaseWebConfig) {
  const [{ getApps, initializeApp }, sdk] = await Promise.all([
    import("@firebase/app"),
    import("@firebase/messaging"),
  ]);
  if (!(await sdk.isSupported())) return undefined;
  const { vapidKey: _vapidKey, ...options } = config;
  const app =
    getApps().find((candidate: { name: string }) => candidate.name === APP_NAME) ??
    initializeApp(options, APP_NAME);
  return { sdk, instance: sdk.getMessaging(app) };
}

export async function messagingToken(
  config: FirebaseWebConfig,
  serviceWorkerRegistration: ServiceWorkerRegistration,
): Promise<string | undefined> {
  const loaded = await messaging(config);
  if (!loaded) return undefined;
  const token = await loaded.sdk.getToken(loaded.instance, {
    vapidKey: config.vapidKey,
    serviceWorkerRegistration,
  });
  return token || undefined;
}

export async function deleteMessagingToken(
  config: FirebaseWebConfig,
): Promise<void> {
  const loaded = await messaging(config);
  if (loaded) await loaded.sdk.deleteToken(loaded.instance);
}
