import { groupPermissions } from "./group-permissions";
import { FamilySpaceNote, useOpenGroupRole } from "./FamilyContext";
import { loginsNote } from "./family";
import { t } from "./i18n/runtime";
import { useEffect, useState } from "react";
import { Eye, EyeOff, KeyRound, Plus, X } from "lucide-react";
import { useQueryClient } from "@tanstack/react-query";
import {
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  TextInput,
  Dialog,
  DialogHeader,
  DialogBody,
  DialogFooter,
  Empty,
  Row,
  Confirm,
} from "./ui";
import { useApiQuery, useSession } from "./session";
import {
  emptyVaultForm,
  vaultDetail,
  vaultFormReady,
  vaultRequest,
  type VaultForm,
  type VaultList,
  type VaultLogin,
} from "./vault";

export const savedLoginsDescription = () =>
  t("savedLogins.yourAgentSignsWebsitesWith");

/** The Settings panel: saved logins in server order, with add and edit. */
export function SavedLogins() {
  const { api } = useSession();
  const permissions = groupPermissions(api.owner, useOpenGroupRole());
  const query = useApiQuery<VaultList>("/vault");
  // undefined: closed; null: adding; a login: editing it.
  const [editing, setEditing] = useState<VaultLogin | null>();
  if (query.isPending) return <Loading />;
  if (!query.data && query.error)
    return <ErrorNotice error={query.error} retry={() => void query.refetch()} />;
  if (!query.data?.enabled)
    return <p className="muted">{t("savedLogins.savedLoginsAreNotAvailable")}</p>;
  return (
    <VStack gap={4}>
      <FamilySpaceNote text={loginsNote} />
      {query.data.logins.length ? (
        query.data.logins.map((login) => (
          <HStack key={login.id} vAlign="center" gap={2}>
            <Row title={login.name} detail={[vaultDetail(login), login.author ? t("savedLogins.savedBy", { name: login.author.name }) : ""]
              .filter(Boolean).join(" · ")} icon={KeyRound}
              onClick={permissions.ownsItem(login.author) ? () => setEditing(login) : undefined} />
            {!permissions.ownsItem(login.author) && permissions.managesItem(login.author) && <Confirm
              title={t("savedLogins.deleteThisLogin")}
              description={t("savedLogins.yourAgentWillNoLonger")}
              action={async () => {
                await api.mutate(`/vault/logins/${encodeURIComponent(login.id)}`, {}, "DELETE");
                void query.refetch();
              }} />}
          </HStack>
        ))
      ) : (
        <Empty
          title={t("savedLogins.noSavedLogins")}
          body={t("savedLogins.addLoginYourAgentCan")}
          icon={KeyRound}
        />
      )}
      <HStack>
        <Button
          label={t("savedLogins.addLogin")}
          variant="primary"
          icon={<Plus />}
          onClick={() => setEditing(null)}
        />
      </HStack>
      {editing !== undefined && (!editing || permissions.ownsItem(query.data.logins.find((login) => login.id === editing.id)?.author)) && (
        <LoginDialog
          key={editing?.id ?? "new"}
          login={editing ?? undefined}
          close={() => setEditing(undefined)}
        />
      )}
    </VStack>
  );
}

/** Add or edit one login. The password exists only in this dialog's state. */
function LoginDialog({
  login,
  close,
}: {
  login?: VaultLogin;
  close: () => void;
}) {
  const { api } = useSession();
  const queryClient = useQueryClient();
  // The client chooses the new login's ID, so a retried save cannot add it twice.
  const [id] = useState(() => login?.id ?? crypto.randomUUID());
  const [form, setForm] = useState<VaultForm | undefined>(() =>
    login ? undefined : emptyVaultForm(),
  );
  const [saved, setSaved] = useState<{ password: string }>();
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (!login) return;
    // Read once with the password; never through the shared query cache.
    const request = new AbortController();
    api
      .get<VaultLogin & { password: string }>(
        `/vault/logins/${login.id}`,
        request.signal,
      )
      .then((full) => {
        setSaved({ password: full.password });
        setForm({
          name: full.name,
          username: full.username,
          password: full.password,
          websites: full.websites.length ? full.websites : [""],
        });
      })
      .catch((e) => !request.signal.aborted && setError(e));
    return () => request.abort();
  }, [api, login]);
  const update = (patch: Partial<VaultForm>) =>
    setForm((current) => current && { ...current, ...patch });
  async function save() {
    if (!form || !vaultFormReady(form)) return;
    setBusy(true);
    setError(undefined);
    try {
      if (login)
        await api.mutate(`/vault/logins/${id}`, vaultRequest(form, saved), "PUT");
      else await api.mutate("/vault/logins", { id, ...vaultRequest(form) });
      await queryClient.invalidateQueries({ queryKey: ["/vault"] });
      close();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  const dismiss = (open: boolean) => !open && !busy && close();
  return (
    <Dialog isOpen onOpenChange={dismiss} purpose="form" width={520}>
      <DialogHeader
        title={login ? login.name : t("savedLogins.addLogin")}
        onOpenChange={dismiss}
      />
      <DialogBody>
        {!form ? (
          error ? (
            <ErrorNotice error={error} />
          ) : (
            <Loading />
          )
        ) : (
          <>
            <TextInput
              label={t("customConnectorDialog.name")}
              width="100%"
              value={form.name}
              placeholder="Chase"
              hasAutoFocus={!login}
              onChange={(name) => update({ name })}
            />
            <TextInput
              label={t("savedLogins.username")}
              width="100%"
              isOptional
              autoComplete="off"
              value={form.username}
              onChange={(username) => update({ username })}
            />
            <HStack gap={2} vAlign="end">
              <TextInput
                label={t("personalBrowser.password")}
                type={showPassword ? "text" : "password"}
                width="100%"
                autoComplete="new-password"
                value={form.password}
                onChange={(password) => update({ password })}
              />
              <Button
                label={showPassword ? t("personalBrowser.hidePassword") : t("personalBrowser.showPassword")}
                icon={showPassword ? <EyeOff /> : <Eye />}
                isIconOnly
                variant="ghost"
                onClick={() => setShowPassword(!showPassword)}
              />
            </HStack>
            <VStack gap={2}>
              {form.websites.map((site, index) => (
                <HStack key={index} gap={2} vAlign="end">
                  <TextInput
                    label={index ? t("savedLogins.websiteValue", { value: index + 1 }) : t("profileLinks.website")}
                    isLabelHidden={index > 0}
                    width="100%"
                    placeholder="example.com"
                    value={site}
                    onChange={(value) =>
                      update({
                        websites: form.websites.map((s, i) =>
                          i === index ? value : s,
                        ),
                      })
                    }
                  />
                  {form.websites.length > 1 && (
                    <Button
                      label={t("savedLogins.removeWebsite")}
                      icon={<X />}
                      isIconOnly
                      variant="ghost"
                      onClick={() =>
                        update({
                          websites: form.websites.filter((_, i) => i !== index),
                        })
                      }
                    />
                  )}
                </HStack>
              ))}
              {form.websites.length < 10 && (
                <HStack>
                  <Button
                    label={t("savedLogins.addWebsite")}
                    variant="ghost"
                    icon={<Plus />}
                    onClick={() => update({ websites: [...form.websites, ""] })}
                  />
                </HStack>
              )}
            </VStack>
            <p className="muted settings-help">
              {t("savedLogins.yourAgentFillsThisLogin")}
            </p>
            {!!error && <ErrorNotice error={error} />}
          </>
        )}
      </DialogBody>
      <DialogFooter>
        {login && form && (
          <Confirm
            title={t("savedLogins.deleteThisLogin")}
            description={t("savedLogins.yourAgentWillNoLonger")}
            action={async () => {
              await api.mutate(`/vault/logins/${id}`, {}, "DELETE");
              await queryClient.invalidateQueries({ queryKey: ["/vault"] });
              close();
            }}
          />
        )}
        <Button label={t("settings.cancel")} isDisabled={busy} onClick={close} />
        <Button
          label={t("settings.save")}
          variant="primary"
          isLoading={busy}
          isDisabled={!form || !vaultFormReady(form)}
          onClick={() => void save()}
        />
      </DialogFooter>
    </Dialog>
  );
}
