import { loadGodot } from "../../vendor/game-runtime/web/godot-engine";

const raw = (part: Promise<{ default: string }>) => part.then(module => module.default);

export const godot = () => import("../.godot/godot.wasm.gz?url").then(wasm => loadGodot({
  wasm: wasm.default,
  script: () => raw(import("../../vendor/game-runtime/minigames/godot/godot.js?raw")),
  mixer: () => raw(import("../../vendor/game-runtime/minigames/godot/godot.audio.worklet.js?raw")),
  position: () => raw(import("../../vendor/game-runtime/minigames/godot/godot.audio.position.worklet.js?raw")),
}));
