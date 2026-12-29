export function validPackAsset(path: string, data: Uint8Array): boolean {
  const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const text = (offset: number, size: number) => String.fromCharCode(...data.subarray(offset, offset + size));
  const dimensions = (w: number, h: number) => w > 0 && h > 0 && w <= 8192 && h <= 8192 && w * h <= 16777216;
  try {
    switch (path.split(".").at(-1)) {
      case "png": {
        if (data.length < 45 || text(0, 8) !== "\x89PNG\r\n\x1a\n" || view.getUint32(8) !== 13 || text(12, 4) !== "IHDR" || !dimensions(view.getUint32(16), view.getUint32(20))) return false;
        let offset = 8, image = false;
        while (offset + 12 <= data.length) {
          const size = view.getUint32(offset), kind = text(offset + 4, 4);
          if (size > data.length - offset - 12) return false;
          image ||= kind === "IDAT";
          offset += size + 12;
          if (kind === "IEND") return image && size === 0 && offset === data.length;
        }
        return false;
      }
      case "jpg": case "jpeg": {
        if (data.length < 4 || view.getUint16(0) !== 0xffd8 || view.getUint16(data.length - 2) !== 0xffd9) return false;
        let offset = 2, sized = false;
        while (offset + 4 < data.length) {
          if (data[offset++] !== 255) return false;
          while (data[offset] === 255) offset++;
          const kind = data[offset++];
          if (kind === 218 || kind === 217) break;
          const size = view.getUint16(offset);
          if (size < 2 || size > data.length - offset) return false;
          if ([192,193,194,195,197,198,199,201,202,203,205,206,207].includes(kind)) {
            if (size < 8 || !dimensions(view.getUint16(offset + 5), view.getUint16(offset + 3))) return false;
            sized = true;
          }
          offset += size;
        }
        return sized;
      }
      case "webp": {
        if (data.length < 30 || text(0, 4) !== "RIFF" || text(8, 4) !== "WEBP" || view.getUint32(4, true) + 8 !== data.length) return false;
        const size = view.getUint32(16, true), kind = text(12, 4);
        if (size > data.length - 20) return false;
        if (kind === "VP8X") return dimensions(1 + data[24] + data[25] * 256 + data[26] * 65536, 1 + data[27] + data[28] * 256 + data[29] * 65536);
        if (kind === "VP8L") {
          const bits = view.getUint32(21, true);
          return size >= 5 && data[20] === 47 && dimensions((bits & 16383) + 1, ((bits >>> 14) & 16383) + 1);
        }
        return kind === "VP8 " && size >= 10 && text(23, 3) === "\x9d\x01\x2a" && dimensions(view.getUint16(26, true) & 16383, view.getUint16(28, true) & 16383);
      }
      case "wav": {
        if (data.length < 44 || text(0, 4) !== "RIFF" || text(8, 4) !== "WAVE" || view.getUint32(4, true) + 8 !== data.length) return false;
        let offset = 12, format = false, audio = false;
        while (offset + 8 <= data.length) {
          const size = view.getUint32(offset + 4, true), kind = text(offset, 4);
          if (size > data.length - offset - 8) return false;
          if (kind === "fmt ") {
            if (size < 16 || ![1, 3].includes(view.getUint16(offset + 8, true)) || ![1, 2].includes(view.getUint16(offset + 10, true))) return false;
            const rate = view.getUint32(offset + 12, true);
            if (rate < 8000 || rate > 192000) return false;
            format = true;
          }
          audio ||= kind === "data" && size > 0;
          offset += 8 + size + (size & 1);
        }
        return format && audio && offset === data.length;
      }
      case "mp3": {
        let offset = 0;
        if (text(0, 3) === "ID3") {
          if (data.length < 10 || data.subarray(6, 10).some(value => value >= 128)) return false;
          offset = 10 + data.subarray(6, 10).reduce((size, value) => size * 128 + value, 0);
        }
        return offset + 4 <= data.length && data[offset] === 255 && (data[offset + 1] & 224) === 224 && (data[offset + 1] & 6) !== 0 &&
          (data[offset + 2] & 240) !== 240 && (data[offset + 2] & 240) !== 0 && (data[offset + 2] & 12) !== 12;
      }
      case "bin": {
        if (text(0, 4) !== "glTF") return true;
        if (data.length < 20 || view.getUint32(4, true) !== 2 || view.getUint32(8, true) !== data.length) return false;
        let offset = 12, count = 0;
        while (offset + 8 <= data.length) {
          const size = view.getUint32(offset, true), kind = view.getUint32(offset + 4, true);
          if (size % 4 || size > data.length - offset - 8) return false;
          if (count++ === 0) {
            if (kind !== 0x4e4f534a) return false;
            JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(data.subarray(offset + 8, offset + 8 + size)));
          }
          offset += 8 + size;
        }
        return count > 0 && offset === data.length;
      }
      default: return false;
    }
  } catch { return false; }
}
