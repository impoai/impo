import { useEffect, useState, type ReactNode } from "react";
import { useSession } from "./session";
import { VStack, Button, ErrorNotice } from "./ui";
import { clearAccountStorage } from "./api/outbox";

/** A lost DELETE response is recovered read-only, even after identity removal. */
export function AccountRecovery({ children }: { children: ReactNode }) {
  const { account, api, signOut } = useSession();
  const [checking, setChecking] = useState(true);
  const [deleted, setDeleted] = useState(false);
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const key = `impo:deletion:${encodeURIComponent(account)}`;
        const raw = localStorage.getItem(key);
        if (!raw) return;
        const intent = JSON.parse(raw);
        if (
          intent.confirmed !== true ||
          typeof intent.challengeId !== "string" ||
          typeof intent.token !== "string"
        )
          return;
        const response = await fetch(
          `/api/v1/account/deletions/${encodeURIComponent(intent.challengeId)}`,
          {
            headers: { Authorization: `Bearer ${intent.token}` },
            credentials: "omit",
            cache: "no-store",
            signal: controller.signal,
          },
        );
        if (response.status === 404) return;
        if (!response.ok)
          throw new Error(
            "Couldn't check the status. Your deletion request is still saved; try again when you are online.",
          );
        const receipt = await response.json();
        if (controller.signal.aborted) return;
        localStorage.setItem(
          "impo:deletion-receipt",
          JSON.stringify({ ...receipt, receiptToken: intent.token }),
        );
        localStorage.removeItem(key);
        clearAccountStorage(account, localStorage);
        api.close();
        setDeleted(true);
      } catch (e) {
        if (!controller.signal.aborted) setError(e);
      } finally {
        if (!controller.signal.aborted) setChecking(false);
      }
    })();
    return () => controller.abort();
  }, [account, api]);
  if (checking)
    return (
      <VStack className="app-opening" role="status" aria-busy="true">
        <span className="visually-hidden">Checking your account…</span>
      </VStack>
    );
  if (error)
    return (
      <VStack className="onboarding">
        <VStack className="welcome" gap={6}>
          <ErrorNotice error={error} retry={() => location.reload()} />
        </VStack>
      </VStack>
    );
  if (deleted)
    return (
      <VStack className="onboarding">
        <VStack className="confirmation" gap={5}>
          <h1>Your account is closed.</h1>
          <p className="muted">
            You have been signed out. Your account data is unavailable, and
            cloud cleanup is running. It normally finishes within 24 hours; you
            can check here for confirmation.
          </p>
          <Button
            label="Sign out"
            variant="primary"
            width="100%"
            className="settings-action"
            onClick={() => void signOut()}
          />
        </VStack>
      </VStack>
    );
  return children;
}

interface SavedReceipt {
  requestId: string;
  receiptToken: string;
  status: string;
  appleManualRevocationRequired?: boolean;
}
export function DeletionStatus() {
  const [receipt, setReceipt] = useState<SavedReceipt | null>(() => {
    try {
      const value = JSON.parse(
        localStorage.getItem("impo:deletion-receipt") || "null",
      );
      return value &&
        typeof value.requestId === "string" &&
        typeof value.receiptToken === "string"
        ? value
        : null;
    } catch {
      return null;
    }
  });
  const [error, setError] = useState<unknown>();
  if (!receipt) return null;
  return (
    <VStack className="notice" gap={3}>
      <p>
        {receipt.status === "deleted"
          ? "Your account is deleted. Your account and its cloud cleanup are complete."
          : "Your account is closed. Cloud cleanup is running and normally finishes within 24 hours; you can check here for confirmation."}
      </p>
      {receipt.appleManualRevocationRequired && (
        <p>
          Apple authorization could not be removed automatically. Remove Impo
          from Sign in with Apple in your Apple Account settings. This does not
          delay deletion of your Impo account.
        </p>
      )}
      {!!error && <ErrorNotice error={error} />}
      <Button
        label="Check deletion status"
        clickAction={async () => {
          setError(undefined);
          try {
            const response = await fetch(
              `/api/v1/account/deletions/${encodeURIComponent(receipt.requestId)}`,
              {
                headers: { Authorization: `Bearer ${receipt.receiptToken}` },
                credentials: "omit",
                cache: "no-store",
                signal: AbortSignal.timeout(20000),
              },
            );
            if (!response.ok)
              throw new Error(
                "Couldn't check the status. Your deletion request is still saved; try again when you are online.",
              );
            const updated = { ...receipt, ...(await response.json()) };
            if (
              JSON.parse(
                localStorage.getItem("impo:deletion-receipt") || "null",
              )?.requestId === receipt.requestId
            ) {
              localStorage.setItem(
                "impo:deletion-receipt",
                JSON.stringify(updated),
              );
              setReceipt(updated);
            }
          } catch (e) {
            setError(e);
          }
        }}
      />
      <Button
        label="Dismiss receipt on this browser"
        variant="ghost"
        onClick={() => {
          localStorage.removeItem("impo:deletion-receipt");
          setReceipt(null);
        }}
      />
    </VStack>
  );
}
