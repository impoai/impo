const key = "impo:device-id";
const pattern =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

export type DeviceStorage = Pick<Storage, "getItem" | "setItem">;

let unsaved: string | undefined;

export function deviceStorage(desktop: boolean): DeviceStorage | undefined {
  try {
    return desktop ? globalThis.localStorage : globalThis.sessionStorage;
  } catch {
    return undefined;
  }
}

function kept(storage: DeviceStorage | undefined) {
  try {
    const value = storage?.getItem(key);
    return value && pattern.test(value) ? value : undefined;
  } catch {
    return undefined;
  }
}

function keep(storage: DeviceStorage | undefined, id: string) {
  try {
    storage?.setItem(key, id);
    return storage?.getItem(key) === id;
  } catch {
    return false;
  }
}

export function deviceId(
  storage: DeviceStorage | undefined,
  random: () => string = () => crypto.randomUUID(),
): string {
  const saved = kept(storage);
  if (saved) return saved;
  const id = unsaved ?? random().toLowerCase();
  if (keep(storage, id)) return id;
  unsaved = id;
  return id;
}
