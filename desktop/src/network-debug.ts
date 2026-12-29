import { meteredFetch, NetworkMeter } from "../../contracts/network-meter";

export const desktopNetworkMeter = new NetworkMeter();

export function debugFetch(fetcher: typeof fetch, input: string | URL, init: RequestInit, path?: string) {
  return desktopNetworkMeter.enabled ? meteredFetch(desktopNetworkMeter, fetcher, input, init, { path }) : fetcher(input, init);
}
