import { debugFetch } from "./network-debug";
import { t } from "./i18n/runtime";
import { acceptLanguage } from "./i18n/runtime";
import { useEffect, useState, type ReactNode } from "react";
import { useSession } from "./session";
import { VStack, Button, ErrorNotice } from "./ui";
import { clearAccountStorage } from "./api/outbox";
import { deleteGameStorage } from "./mini-game-storage";
import { showDeletionOnSignOut, takeDeletionNotice, type DeletionReceipt } from "./account-deletion-notice";

/** A lost DELETE response is recovered read-only, even after identity removal. */
export function AccountRecovery({ children }: { children: ReactNode }) {
  const { account, api, signOut } = useSession();
  const [checking, setChecking] = useState(() => {
    try {
      return localStorage.getItem(`impo:deletion:${encodeURIComponent(account)}`) !== null;
    } catch {
      return true;
    }
  });
  const [deleted, setDeleted] = useState(false);
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    takeDeletionNotice();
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
        const response = await debugFetch(
          `/api/v1/account/deletions/${encodeURIComponent(intent.challengeId)}`,
          {
            headers: { ...acceptLanguage(), Authorization: `Bearer ${intent.token}` },
            credentials: "omit",
            cache: "no-store",
            signal: controller.signal,
          },
        );
        if (response.status === 404) return;
        if (!response.ok)
          throw new Error(
            t("accountRecovery.couldnTCheckStatusYour"),
          );
        const receipt = await response.json();
        if (controller.signal.aborted) return;
        if (window.impoDesktop?.platform === "darwin") await window.impoDesktop.eraseDeletedAccountRewinds?.({ account, challengeId: intent.challengeId });
        showDeletionOnSignOut({ ...receipt, receiptToken: intent.token });
        localStorage.removeItem(key);
        api.close();
        await clearAccountStorage(account, localStorage);
        await deleteGameStorage(account);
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
        <span className="visually-hidden">{t("accountRecovery.checkingYourAccount")}</span>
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
          <h1>{t("settings.yourAccountClosed")}</h1>
          <p className="muted">
            {t("settings.youHaveBeenSignedOut")}
          </p>
          <Button
            label={t("settings.signOut")}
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

export function DeletionStatus() {
  const [receipt, setReceipt] = useState<DeletionReceipt | null>(null);
  useEffect(() => {
    const notice = takeDeletionNotice();
    if (notice) setReceipt(notice);
  }, []);
  const [error, setError] = useState<unknown>();
  if (!receipt) return null;
  return (
    <VStack className="notice" gap={3}>
      <p>
        {receipt.status === "deleted"
          ? t("accountRecovery.yourAccountDeletedYourAccount")
          : t("accountRecovery.yourAccountClosedCloudCleanup")}
      </p>
      {receipt.appleManualRevocationRequired && (
        <p>
          {t("settings.appleAuthorizationCouldNotBe")}
        </p>
      )}
      {!!error && <ErrorNotice error={error} />}
      <Button
        label={t("accountRecovery.checkDeletionStatus")}
        clickAction={async () => {
          setError(undefined);
          try {
            const response = await debugFetch(
              `/api/v1/account/deletions/${encodeURIComponent(receipt.requestId)}`,
              {
                headers: { ...acceptLanguage(), Authorization: `Bearer ${receipt.receiptToken}` },
                credentials: "omit",
                cache: "no-store",
                signal: AbortSignal.timeout(20000),
              },
            );
            if (!response.ok)
              throw new Error(
                t("accountRecovery.couldnTCheckStatusYour"),
              );
            const updated = await response.json();
            if (updated.requestId === receipt.requestId) {
              setReceipt((shown) => shown?.requestId === receipt.requestId ? { ...shown, ...updated } : shown);
            }
          } catch (e) {
            setError(e);
          }
        }}
      />
      <Button
        label={t("accountRecovery.dismissReceiptThisBrowser")}
        variant="ghost"
        onClick={() => setReceipt(null)}
      />
    </VStack>
  );
}
