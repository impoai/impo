export class BlobParts {
  private parts: { start: number; blob: Blob }[] = [];
  size = 0;

  write(position: number, data: Uint8Array<ArrayBuffer>) {
    if (position > this.size) throw new Error("The video was written with a gap");
    const end = position + data.byteLength;
    const kept = this.parts.flatMap((part) => {
      const partEnd = part.start + part.blob.size;
      if (partEnd <= position || part.start >= end) return [part];
      return [
        ...(part.start < position ? [{ start: part.start, blob: part.blob.slice(0, position - part.start) }] : []),
        ...(partEnd > end ? [{ start: end, blob: part.blob.slice(end - part.start) }] : []),
      ];
    });
    this.parts = [...kept, { start: position, blob: new Blob([data]) }].sort((a, b) => a.start - b.start);
    this.size = Math.max(this.size, end);
  }

  file(name: string, type: string) {
    return new File(this.parts.map((part) => part.blob), name, { type });
  }
}
