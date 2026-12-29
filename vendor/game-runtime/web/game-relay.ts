/**
 * Page script for the frame between the player and the game: a function that checks a message with bytes and returns the
 * arguments that pass it on, or nothing. Every other message between the two is a string.
 */
export const hostBytes = `(data => {
  if (data?.t === 'engine' && data.wasm instanceof ArrayBuffer) return [{ t: 'engine', wasm: data.wasm }, [data.wasm]];
  if (data?.t === 'model' && typeof data.name === 'string' && data.bytes instanceof ArrayBuffer)
    return [{ t: 'model', name: data.name, bytes: data.bytes }, [data.bytes]];
  if (data?.t === 'camera' && data.pixels instanceof ArrayBuffer) {
    const { key, width, height, pixels } = data;
    return [{ t: 'camera', key, width, height, pixels }, [pixels]];
  }
})`;
