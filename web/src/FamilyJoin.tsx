import { GroupRulesList } from "./GroupRulesList";
import { t } from "./i18n/runtime";
import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ClipboardEvent,
  type ReactNode,
} from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { CircleAlert, ShieldCheck } from "lucide-react";
import { ApiError } from "./api/client";
import { AIDisclosureText } from "./AIConsent";
import { needsDisplayName } from "./display-name";
import { RequiredName } from "./RequiredName";
import { personalAgentName } from "./personal-agent";
import { FacePile, PersonAvatar, useActiveOwner } from "./FamilyContext";
import { expires, shortDate } from "./family";
import {
  checkCode,
  codeFieldText,
  inLine,
  joinFromAddress,
  joinMessage,
  joinText,
  normalizedCode,
  pastedCode,
  redeemCode,
  type CodeInvite,
} from "./family-join";
import { saveProfile, useProfile, useSession } from "./session";
import { Button, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, TextInput, VStack } from "./ui";

// Joining a Family with a code (contracts/family-everyday.md, Invite codes and Invite links): the code, who invited
// the person, then signing in the way Impo always signs people in. Whoever is signed in joins, and the app opens the
// Family. The same steps and copy as iOS FamilyJoinFlow. The join outlives the sign-in it may need, so it lives above
// the signed-in app; a sign-in that leaves the page (Apple, Google) finds the code again when it comes back.

type Step = "code" | "found" | "name" | "joining" | "already";
interface JoinState {
  open: boolean;
  /** Each join the person starts gets its own; an answer for an earlier join can't change this one. */
  id: number;
  step: Step;
  /** The field as shown: up to 8 letters with the dash after the fourth. */
  code: string;
  /** Check the code at once: it came from an invite link or a copied invite. */
  checkNow: boolean;
  checked?: string;
  invite?: CodeInvite;
  allowAI: boolean;
  /** The person went to sign in; the code waits until they are signed in, then this screen comes back. */
  waitingForSignIn: boolean;
  joinError?: string;
}
interface Join {
  state: JoinState;
  update(change: Partial<JoinState>): void;
  /** Changes join `id` only while it is open and still at `step`: a join the person closed or replaced stays. */
  updateIf(id: number, step: Step, change: Partial<JoinState>): void;
  start(code?: string): void;
  close(): void;
}
const initial: JoinState = {
  open: false,
  id: 0,
  step: "code",
  code: "",
  checkNow: false,
  allowAI: false,
  waitingForSignIn: false,
};
/** The join after a late answer for join `id` at `step`: changed only if that join is still the one on screen there. */
export const settledJoin = <S extends Pick<JoinState, "open" | "id" | "step">>(
  current: S,
  id: number,
  step: Step,
  change: Partial<S>,
): S => (current.open && current.id === id && current.step === step ? { ...current, ...change } : current);
const JoinContext = createContext<Join | null>(null);
export const useFamilyJoin = () => useContext(JoinContext)!;

/** The code of a join that went to sign in, for a sign-in that leaves the page and comes back. */
const pendingKey = "impo:join:pending";
function pendingCode(): string | undefined {
  try {
    const code = sessionStorage.getItem(pendingKey);
    sessionStorage.removeItem(pendingKey);
    return code ? normalizedCode(code) : undefined;
  } catch {
    return undefined;
  }
}
function keepPending(code: string | undefined) {
  try {
    if (code) sessionStorage.setItem(pendingKey, code);
    else sessionStorage.removeItem(pendingKey);
  } catch {
    // The join on this page still waits; only a sign-in that leaves the page loses the code.
  }
}

export function FamilyJoinProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState(initial);
  const ids = useRef(0);
  const value = useMemo<Join>(
    () => ({
      state,
      update: (change) => {
        if (change.waitingForSignIn) keepPending(state.checked);
        setState((current) => ({ ...current, ...change }));
      },
      updateIf: (id, step, change) => setState((current) => settledJoin(current, id, step, change)),
      start: (code) => {
        const id = ++ids.current;
        setState((current) =>
          current.open
            ? current
            : { ...initial, open: true, id, code: code ? codeFieldText(code) : "", checkNow: !!code },
        );
      },
      close: () => {
        keepPending(undefined);
        setState(initial);
      },
    }),
    [state],
  );
  // The invite page sends a computer to /app?join=ABCD-EF23: the join opens with that code and checks it. The code
  // leaves the address at once, so a reload or a copied address does not open it again.
  const start = value.start;
  useEffect(() => {
    const join = joinFromAddress(window.location.href);
    if (join) window.history.replaceState(window.history.state, "", join.address);
    const code = join?.code ?? pendingCode();
    if (code) start(code);
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  return <JoinContext.Provider value={value}>{children}</JoinContext.Provider>;
}

/** The join over the welcome screen, before anyone is signed in. */
export function SignedOutJoin() {
  const join = useFamilyJoin();
  if (!join.state.open || join.state.waitingForSignIn) return null;
  return (
    <JoinDialog>
      {join.state.step === "code" && <CodeStep />}
      {join.state.step === "found" && <FoundStep signedIn={false} consented={false} />}
    </JoinDialog>
  );
}

/** The join in the signed-in app: the same steps, then the code is redeemed as this account. */
export function SignedInJoin() {
  const join = useFamilyJoin();
  const { state, update } = join;
  const profile = useProfile().data;
  const consented = profile?.aiConsent === true;
  // Back from signing in: the invite shows again, now with Join.
  useEffect(() => {
    if (state.open && state.waitingForSignIn) {
      keepPending(undefined);
      update({ waitingForSignIn: false, step: state.invite ? "found" : "code", checkNow: !state.invite && !!state.code });
    }
  }, [state.open, state.waitingForSignIn, state.invite, state.code, update]);
  if (!state.open || state.waitingForSignIn) return null;
  if (state.step === "name")
    return (
      <RequiredName
        agent={personalAgentName()}
        onSaved={() => join.updateIf(state.id, "name", { step: "joining" })}
      />
    );
  return (
    <JoinDialog>
      {state.step === "code" && <CodeStep />}
      {state.step === "found" && <FoundStep signedIn consented={consented} />}
      {state.step === "joining" && <Redeem />}
      {state.step === "already" && <AlreadyStep />}
    </JoinDialog>
  );
}

function JoinDialog({ children }: { children: ReactNode }) {
  const join = useFamilyJoin();
  const busy = join.state.step === "joining";
  return (
    <Dialog isOpen width={520} purpose="form" onOpenChange={(open) => !open && !busy && join.close()}>
      <DialogHeader title={joinText.title} onOpenChange={(open) => !open && !busy && join.close()} />
      <DialogBody className="family-join">{children}</DialogBody>
    </Dialog>
  );
}

function CodeStep() {
  const { state, update, updateIf } = useFamilyJoin();
  const [checking, setChecking] = useState(false);
  const [error, setError] = useState<string>();
  const check = async (raw = state.code) => {
    const code = normalizedCode(raw);
    if (!code) return setError(joinText.codeShape);
    setChecking(true);
    setError(undefined);
    try {
      const invite = await checkCode(code);
      updateIf(state.id, "code", { invite, checked: code, step: "found", joinError: undefined, checkNow: false });
    } catch (failure) {
      setError(joinMessage(failure));
      updateIf(state.id, "code", { checkNow: false });
    } finally {
      setChecking(false);
    }
  };
  // A code from an invite link or a copied invite is checked at once, so a signed-in person joins with one click.
  const checkNow = state.checkNow;
  useEffect(() => {
    if (checkNow) void check();
  }, [checkNow]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <VStack gap={4}>
      <p className="muted">{joinText.intro}</p>
      {window.impoDesktop && <p className="muted">{t("familyJoin.pasteIntoCodeField")}</p>}
      <HStack gap={2} vAlign="end">
        <TextInput
          label={t("familyJoin.inviteCode")}
          placeholder="ABCD-EF23"
          width="100%"
          value={state.code}
          onChange={(code: string) => {
            update({ code: codeFieldText(code) });
            setError(undefined);
          }}
          hasAutoFocus
          onEnter={() => void check()}
          onPaste={(event: ClipboardEvent<HTMLInputElement>) => {
            // A pasted invite message or link becomes its code and is checked at once. A paste into the field needs
            // no clipboard permission, so it is also the Mac app's way in (it has no Paste button, below).
            const found = pastedCode(event.clipboardData.getData("text"));
            if (!found) return;
            event.preventDefault();
            update({ code: found });
            setError(undefined);
            void check(found);
          }}
          data-testid="join-code"
        />
        {/* The Mac app never grants clipboard reads (desktop/src/media-permissions.ts); ⌘V in the field works. */}
        {!window.impoDesktop && (
          <Button
            label={t("familyJoin.paste")}
            onClick={async () => {
              // Reads the clipboard only when clicked.
              const text = (await navigator.clipboard?.readText().catch(() => "")) ?? "";
              const found = pastedCode(text);
              if (!found) return setError(joinText.notACode);
              update({ code: found });
              void check(found);
            }}
            data-testid="join-paste"
          />
        )}
      </HStack>
      {error && (
        <p className="family-error" role="alert" data-testid="join-code-error">
          {error}
        </p>
      )}
      <Button
        label={checking ? t("familyJoin.checking") : t("familyJoin.join")}
        variant="primary"
        width="100%"
        isLoading={checking}
        isDisabled={!normalizedCode(state.code)}
        onClick={() => void check()}
        data-testid="join-check"
      />
      <small>{joinText.codePreview}</small>
    </VStack>
  );
}

function InviteHeader({ invite }: { invite: CodeInvite }) {
  const date = shortDate(invite.expiresAt);
  return (
    <VStack gap={3}>
      <HStack gap={3} vAlign="center">
        <PersonAvatar name={invite.from.name} imageUrl={invite.from.imageUrl} size={52} />
        <VStack gap={1}>
          <h3>{t("smartGroup.invitedTo", { person: invite.from.name || t("common.someone"), group: invite.family.name })}</h3>
          {date && <small>{expires(date)}</small>}
        </VStack>
      </HStack>
      {!!invite.family.people.length && (
        <HStack gap={2} vAlign="center">
          <FacePile people={invite.family.people} size={30} />
          <p className="muted">
            {inLine(
              invite.family.people.map((person) => person.name),
              invite.family.name,
            )}
          </p>
        </HStack>
      )}
    </VStack>
  );
}

/** The AI choice for someone joining: what the Family uses it for, and the full disclosure one click away. */
function Consent({ family }: { family: string }) {
  const [open, setOpen] = useState(false);
  return (
    <VStack gap={2} className="surface tinted" data-testid="join-consent">
      <HStack gap={2} vAlign="center">
        <ShieldCheck />
        <h3>{joinText.consentTitle}</h3>
      </HStack>
      <p>{joinText.consentSummary(family)}</p>
      <p className="muted">{joinText.consentRecipients}</p>
      <p className="muted">{joinText.consentWithdraw}</p>
      <Button
        label={open ? t("familyJoin.hideFullDetails") : t("familyJoin.everythingThatSentWhoReceives")}
        variant="ghost"
        onClick={() => setOpen(!open)}
      />
      {open && <AIDisclosureText />}
    </VStack>
  );
}

function FoundStep({ signedIn, consented }: { signedIn: boolean; consented: boolean }) {
  const { state, update } = useFamilyJoin();
  const invite = state.invite!;
  const family = invite.family.name;
  const [open, setOpen] = useState(false);
  return (
    <VStack gap={4}>
      <InviteHeader invite={invite} />
      <GroupRulesList kind="join" testId="join-rules" />
      {signedIn && (
        <>
          {consented ? (
            <>
              <HStack gap={2} vAlign="start">
                <ShieldCheck />
                <p className="muted">{joinText.allowed(family)}</p>
              </HStack>
              <Button
                label={open ? t("familyJoin.hideWhatSent") : t("familyJoin.whatSentWhoReceives")}
                variant="ghost"
                onClick={() => setOpen(!open)}
              />
              {open && <AIDisclosureText />}
            </>
          ) : (
            <Consent family={family} />
          )}
        </>
      )}
      {state.joinError && (
        <p className="family-error" role="alert" data-testid="join-error">
          {state.joinError}
        </p>
      )}
      <VStack gap={2}>
        {signedIn ? (
          <Button
            label={state.joinError ? t("app.tryAgain") : consented ? t("familyJoin.join") : t("familyJoin.allowJoin")}
            variant="primary"
            width="100%"
            onClick={() => update({ allowAI: !consented, step: "joining", joinError: undefined })}
            data-testid="join-accept"
          />
        ) : (
          <Button
            label={t("app.signJoin")}
            variant="primary"
            width="100%"
            onClick={() => update({ waitingForSignIn: true })}
            data-testid="join-sign-in"
          />
        )}
        <Button
          label={t("familyJoin.useAnotherCode")}
          variant="ghost"
          onClick={() => update({ step: "code", invite: undefined, joinError: undefined })}
        />
      </VStack>
    </VStack>
  );
}

function Redeem() {
  const join = useFamilyJoin();
  const { api } = useSession();
  const cache = useQueryClient();
  const profile = useProfile();
  const { joinFamily } = useActiveOwner();
  const navigate = useNavigate();
  const started = useRef(false);
  useEffect(() => {
    if (started.current || !profile.data) return;
    started.current = true;
    const personal = api.forOwner(undefined);
    const { id, checked, invite, allowAI } = join.state;
    void (async () => {
      try {
        const ready = allowAI && profile.data.aiConsent !== true
          ? await saveProfile(api, cache, { aiConsent: true })
          : profile.data;
        api.controller.signal.throwIfAborted();
        if (needsDisplayName(ready)) {
          join.updateIf(id, "joining", { step: "name", allowAI: false });
          return;
        }
        const family = await redeemCode(personal, checked!, api.controller.signal);
        if (api.controller.signal.aborted) return;
        void cache.cancelQueries();
        void cache.invalidateQueries({ refetchType: "none" });
        joinFamily(family);
        join.close();
        navigate("/");
      } catch (failure) {
        if (api.controller.signal.aborted) return;
        if (
          failure instanceof ApiError &&
          failure.code === "already_in_this_family"
        )
          join.updateIf(id, "joining", { step: "already" });
        else join.updateIf(id, "joining", { step: "found", joinError: joinMessage(failure, invite) });
      }
    })();
  }, [profile.data, api, cache, join, joinFamily, navigate]);
  if (!profile.data && profile.error)
    return <ErrorNotice error={t("app.couldnTRefreshProfile")} retry={() => void profile.refetch()} />;
  return (
    <p className="muted" role="status">
      {t("familyJoin.joiningTitle", { group: join.state.invite?.family.name ?? t("common.theGroup") })}
    </p>
  );
}

function AlreadyStep() {
  const join = useFamilyJoin();
  const mine = join.state.invite?.family.name ?? t("common.thisGroup");
  return (
    <VStack gap={3}>
      <CircleAlert className="family-attention" />
      <h3>{t("familyJoin.alreadyTitle", { group: mine })}</h3>
      <Button label={t("familyJoin.stayMine", { mine })} variant="primary" width="100%" onClick={() => join.close()} />
    </VStack>
  );
}
