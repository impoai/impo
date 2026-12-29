export async function shareOrCopy(
  target: Partial<Pick<Navigator, "canShare" | "share">> & { clipboard: Pick<Clipboard, "writeText"> },
  payload: ShareData & { text: string },
): Promise<"shared" | "copied" | "cancelled"> {
  if (target.share && (target.canShare?.(payload) ?? !payload.files?.length)) {
    try {
      await target.share(payload);
      return "shared";
    } catch (error) {
      if (error instanceof DOMException && error.name === "AbortError") return "cancelled";
      if (!(error instanceof DOMException && ["NotAllowedError", "NotSupportedError"].includes(error.name))) throw error;
    }
  }
  await target.clipboard.writeText(payload.text);
  return "copied";
}
