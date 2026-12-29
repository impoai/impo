import { runtimeVersion, trackingRuntime } from "../../vendor/game-runtime/web/mini-game-runtime";

export const hostRuntime = trackingRuntime;
export const hostVersion = runtimeVersion(hostRuntime);
