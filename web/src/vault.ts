import type { MessageAuthor } from "./api/types";
import { t } from "./i18n/runtime";
/** Saved website logins the agent fills in the browser (contracts/vault.md). */
export interface VaultLogin {
  author?: MessageAuthor | null;
  id: string;
  name: string;
  username: string;
  websites: string[];
  updatedAt: string;
}
export interface VaultList {
  enabled: boolean;
  logins: VaultLogin[];
}
/** Form state; the password lives only here while the form is open. */
export interface VaultForm {
  name: string;
  username: string;
  password: string;
  websites: string[];
}

export const emptyVaultForm = (): VaultForm => ({
  name: "",
  username: "",
  password: "",
  websites: [""],
});

export function vaultFormReady(form: VaultForm) {
  return (
    !!form.name.trim() &&
    !!form.password &&
    form.websites.some((site) => site.trim())
  );
}

/**
 * The create (POST) or edit (PUT) body. An edit omits the password unless it
 * changed, so the server keeps the saved one.
 */
export function vaultRequest(
  form: VaultForm,
  edit?: { password: string },
): Record<string, unknown> {
  const body: Record<string, unknown> = {
    name: form.name.trim(),
    username: form.username,
    websites: [
      ...new Set(form.websites.map((site) => site.trim()).filter(Boolean)),
    ],
  };
  if (!edit || form.password !== edit.password) body.password = form.password;
  return body;
}

/** The list line under a login's name: its username and first website. */
export const vaultDetail = (login: VaultLogin) =>
  [login.username, login.websites[0]].filter(Boolean).join(" · ");

/** The saved login a sign-in form updates: the first one whose websites cover the host. */
export const vaultLoginFor = (logins: VaultLogin[], website: string) =>
  logins.find((login) =>
    login.websites.some(
      (site) => website === site || website.endsWith(`.${site}`),
    ),
  );

/** The follow-up a sign-in form sends; it names the website, never the login. */
export const signInMessage = (website: string) =>
  t("vault.iSavedMyLoginWebsite", { website });
