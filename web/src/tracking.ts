import body from "../../vendor/game-runtime/minigames/tracking/vision-body.bin?url";
import detector from "../../vendor/game-runtime/minigames/tracking/vision-hand-detector.bin?url";
import landmark from "../../vendor/game-runtime/minigames/tracking/vision-hand-landmark.bin?url";
import { GameCamera } from "../../vendor/game-runtime/web/game-camera";
import type { Tracking } from "../../vendor/game-runtime/web/mini-game-runtime";
import { loadTrackingModel, type TrackingModel } from "../../vendor/game-runtime/web/tracking-engine";

const addresses: Record<TrackingModel, string> = { "vision-body": body, "vision-hand-detector": detector, "vision-hand-landmark": landmark };

export interface GameInputs { camera: boolean; tracking?: { kind: Tracking; script: string } }

export const trackingModel = (name: TrackingModel) => loadTrackingModel(name, addresses[name]);

export async function gameInputs(game: { camera: boolean; tracking?: Tracking }): Promise<GameInputs> {
  const script = game.tracking && (await import("../../vendor/game-runtime/minigames/tracking/tracking.js?raw")).default;
  return { camera: game.camera && GameCamera.available(), ...(game.tracking && script && { tracking: { kind: game.tracking, script } }) };
}
