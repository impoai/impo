export interface DeletionReceipt {
  requestId: string;
  receiptToken: string;
  status: string;
  appleManualRevocationRequired?: boolean;
}

const noticeKey = "impo:deletion-notice";

export function showDeletionOnSignOut(receipt: DeletionReceipt) {
  try {
    sessionStorage.setItem(noticeKey, JSON.stringify(receipt));
  } catch {
    return;
  }
}

export function takeDeletionNotice(): DeletionReceipt | null {
  try {
    localStorage.removeItem("impo:deletion-receipt");
  } catch {}
  try {
    const raw = sessionStorage.getItem(noticeKey);
    if (!raw) return null;
    sessionStorage.removeItem(noticeKey);
    const value = JSON.parse(raw);
    return typeof value?.requestId === "string" && typeof value.receiptToken === "string" &&
      (value.status === "deleting" || value.status === "deleted") ? value : null;
  } catch {
    return null;
  }
}
