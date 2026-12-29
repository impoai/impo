export interface GodotEngine {
  script: string;
  worklets: Record<string, string>;
  wasm: ArrayBuffer;
}

const wasmBytes = 37_700_666;
let kept: Promise<GodotEngine> | undefined;

/** Fetches the engine once per page. `wasm` is the address of godot.wasm compressed with gzip. */
export function loadGodot(files: { wasm: string; script: () => Promise<string>; mixer: () => Promise<string>; position: () => Promise<string> }): Promise<GodotEngine> {
  if (kept) return kept;
  const loading = (async () => {
    const [response, script, mixer, position] = await Promise.all([fetch(files.wasm, { credentials: "omit" }), files.script(), files.mixer(), files.position()]);
    if (!response.ok || !response.body) throw new Error("Godot engine unavailable");
    let wasm = await response.arrayBuffer();
    const head = new Uint8Array(wasm, 0, 2);
    // Some servers label a .gz file with Content-Encoding, and then the browser has already expanded it.
    if (head[0] === 0x1f && head[1] === 0x8b)
      wasm = await new Response(new Blob([wasm]).stream().pipeThrough(new DecompressionStream("gzip"))).arrayBuffer();
    if (wasm.byteLength !== wasmBytes) throw new Error("Godot engine unavailable");
    return { script, worklets: { "godot.audio.worklet.js": mixer, "godot.audio.position.worklet.js": position }, wasm };
  })();
  kept = loading;
  loading.catch(() => { if (kept === loading) kept = undefined; });
  return loading;
}
