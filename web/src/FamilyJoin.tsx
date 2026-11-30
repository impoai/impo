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
import { CircleAlert, MapPin, Plus, ShieldCheck, User, Users } from "lucide-react";
import { ApiError } from "./api/client";
import { AIDisclosureText } from "./AIConsent";
import { FacePile, PersonAvatar, useFamily, useSwitchSpace } from "./FamilyContext";
import { expires, familyText, shortDate } from "./family";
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
import { Button, Dialog, DialogBody, DialogHeader, HStack, TextInput, VStack } from "./ui";

// Joining a Family with a code (contracts/family-everyday.md, Invite codes and Invite links): the code, who invited
// the person, then signing in the way Impo always signs people in. Whoever is signed in joins, and the app opens the
// Family. The same steps and copy as iOS FamilyJoinFlow. The join outlives the sign-in it may need, so it lives above
// the signed-in app; a sign-in that leaves the page (Apple, Google) finds the code again when it comes back.

type Step = "code" | "found" | "joining" | "already";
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
  alreadyReason?: string;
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
  const consented = useProfile().data?.aiConsent === true;
  // Back from signing in: the invite shows again, now with Join.
  useEffect(() => {
    if (state.open && state.waitingForSignIn) {
      keepPending(undefined);
      update({ waitingForSignIn: false, step: state.invite ? "found" : "code", checkNow: !state.invite && !!state.code });
    }
  }, [state.open, state.waitingForSignIn, state.invite, state.code, update]);
  if (!state.open || state.waitingForSignIn) return null;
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
  const { state, update } = useFamilyJoin();
  const [checking, setChecking] = useState(false);
  const [error, setError] = useState<string>();
  const check = async (raw = state.code) => {
    const code = normalizedCode(raw);
    if (!code) return setError(joinText.codeShape);
    setChecking(true);
    setError(undefined);
    try {
      const invite = await checkCode(code);
      update({ invite, checked: code, step: "found", joinError: undefined, checkNow: false });
    } catch (failure) {
      setError(joinMessage(failure));
      update({ checkNow: false });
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
      <HStack gap={2} vAlign="end">
        <TextInput
          label="Invite code"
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
            label="Paste"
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
        label={checking ? "Checking…" : "Join"}
        variant="primary"
        width="100%"
        isLoading={checking}
        isDisabled={!normalizedCode(state.code)}
        onClick={() => void check()}
        data-testid="join-check"
      />
      <small>{joinText.oneFamily}</small>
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
          <h3>
            {invite.from.name || "Someone"} invited you to {invite.family.name}
          </h3>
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
        label={open ? "Hide the full details" : "Everything that is sent and who receives it"}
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
      {signedIn ? (
        <>
          <ChangeRow icon={<Plus />} bold={joinText.added} rest={joinText.addedDetail(family)} />
          <ChangeRow icon={<User />} bold={joinText.yours} rest={joinText.yoursDetail} />
          <ChangeRow icon={<Users />} bold={joinText.seen(family)} rest={joinText.seenDetail} />
          <LocationRow family={family} />
          {consented ? (
            <>
              <HStack gap={2} vAlign="start">
                <ShieldCheck />
                <p className="muted">{joinText.allowed(family)}</p>
              </HStack>
              <Button
                label={open ? "Hide what is sent" : "What is sent and who receives it"}
                variant="ghost"
                onClick={() => setOpen(!open)}
              />
              {open && <AIDisclosureText />}
            </>
          ) : (
            <Consent family={family} />
          )}
        </>
      ) : (
        <>
          <ChangeRow icon={<Users />} bold={joinText.shared(family)} rest={joinText.sharedDetail} />
          <LocationRow family={family} />
          <ChangeRow icon={<User />} bold={joinText.signIn} rest={joinText.signInDetail} />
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
            label={state.joinError ? "Try again" : consented ? `Join ${family}` : "Allow and join"}
            variant="primary"
            width="100%"
            onClick={() => update({ allowAI: !consented, step: "joining", joinError: undefined })}
            data-testid="join-accept"
          />
        ) : (
          <Button
            label="Sign in to join"
            variant="primary"
            width="100%"
            onClick={() => update({ waitingForSignIn: true })}
            data-testid="join-sign-in"
          />
        )}
        <Button
          label="Use another code"
          variant="ghost"
          onClick={() => update({ step: "code", invite: undefined, joinError: undefined })}
        />
      </VStack>
    </VStack>
  );
}

function LocationRow({ family }: { family: string }) {
  return <ChangeRow icon={<MapPin />} bold={familyText.locationTitle} rest={familyText.locationDetail(family)} />;
}

function ChangeRow({ icon, bold, rest }: { icon: ReactNode; bold: string; rest: string }) {
  return (
    <HStack gap={3} vAlign="start" className="family-change">
      <span className="family-change-icon" aria-hidden>
        {icon}
      </span>
      <p>
        <b>{bold}</b> {rest}
      </p>
    </HStack>
  );
}

/**
 * Signed in: records the AI choice when it was asked here, then redeems the code as the person (no `Impo-Owner`). A
 * retry after a lost answer returns the same Family. Then the app opens the Family.
 */
function Redeem() {
  const join = useFamilyJoin();
  const { api } = useSession();
  const cache = useQueryClient();
  const profile = useProfile();
  const switchSpace = useSwitchSpace();
  const navigate = useNavigate();
  const started = useRef(false);
  useEffect(() => {
    if (started.current || !profile.data) return;
    started.current = true;
    const personal = api.forOwner(undefined);
    void (async () => {
      try {
        if (join.state.allowAI && profile.data.aiConsent !== true)
          await saveProfile(personal, cache, { aiConsent: true });
        const family = await redeemCode(personal, join.state.checked!);
        // The code admitted them: the profile now says `family: true`, and the Family is theirs to open.
        await Promise.all([
          cache.invalidateQueries({ queryKey: ["/profile"] }),
          cache.invalidateQueries({ queryKey: ["family"] }),
          cache.invalidateQueries({ queryKey: ["family-invites"] }),
        ]);
        join.close();
        // The Family opens on its Main Chat, wherever the join started (as iOS).
        await switchSpace(family.id, () => navigate("/"));
      } catch (failure) {
        if (
          failure instanceof ApiError &&
          (failure.code === "already_in_family" || failure.code === "already_in_this_family")
        )
          join.update({ step: "already", alreadyReason: failure.code });
        else join.update({ step: "found", joinError: joinMessage(failure) });
      }
    })();
  }, [profile.data, api, cache, join, switchSpace, navigate]);
  return (
    <p className="muted" role="status">
      Joining {join.state.invite?.family.name ?? "the group"}…
    </p>
  );
}

function AlreadyStep() {
  const join = useFamilyJoin();
  const read = useFamily().data?.family?.name;
  const reason = join.state.alreadyReason;
  const other = join.state.invite;
  // A super admin may be in several Families: "this Family" is the one the code is for.
  const mine = (reason === "already_in_this_family" ? other?.family.name : undefined) ?? read ?? "a group";
  return (
    <VStack gap={3}>
      <CircleAlert className="family-attention" />
      <h3>You're already in {mine}.</h3>
      <p>
        {reason === "already_in_this_family"
          ? joinText.alreadyThis(mine)
          : joinText.alreadyOther(other?.from.name || "Someone", other?.family.name ?? "another group", mine)}
      </p>
      <Button label={`Stay in ${mine}`} variant="primary" width="100%" onClick={() => join.close()} />
    </VStack>
  );
}
