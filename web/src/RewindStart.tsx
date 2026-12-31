import { interfaceLanguage, t } from "./i18n/runtime";
import { useEffect, useRef, useState } from "react";
import { Navigate, useLocation, useNavigate } from "react-router";
import { Link } from "@astryxdesign/core/Link";
import { ShieldCheck } from "lucide-react";
import type { DesktopRewindState } from "../../contracts/desktop";
import { desktopRewindHours } from "../../contracts/desktop";
import { bridgeError, useDesktopRewind } from "./DesktopRewind";
import { useDesktopConnection } from "./Desktop";
import { useSwitchSpace } from "./FamilyContext";
import { rewindShortcutAction } from "./rewind-controls";
import { RewindLanguage } from "./RewindLanguage";
import { NoteSettings } from "./DeviceNotes";
import { usePageWork } from "./page-activity";
import { useSession } from "./session";
import {
  readRewindStart,
  rewindLengthCaption,
  rewindLengthLabel,
  rewindStartDefaults,
  rewindStartStorage,
  writeRewindStart,
  type RewindHours,
} from "./rewind-start";
import {
  Button,
  ErrorNotice,
  HStack,
  Loading,
  RewindMark,
  TopBar,
  VStack,
} from "./ui";

export default function RewindStart() {
  const bridge = window.impoDesktop;
  const { state, stateError } = useDesktopRewind();
  const connection = useDesktopConnection();
  const switchSpace = useSwitchSpace();
  const { account, api } = useSession();
  const navigate = useNavigate();
  const { key } = useLocation();
  const started = useRef(false);
  const leave = () => (key === "default" ? navigate("/rewind", { replace: true }) : navigate(-1));
  const live = !started.current && rewindShortcutAction(state?.status) === "live";
  useEffect(() => {
    if (api.owner) switchSpace(undefined);
    else if (live) switchSpace(undefined, () => navigate("/rewind", { replace: true }));
  }, [live, switchSpace, navigate, api.owner]);
  if (!bridge?.rewindLanguages || (state && !state.available)) return <Navigate to="/rewind" replace />;
  if (live || api.owner) return null;
  return (
    <>
      <TopBar title={t("rewindStart.startRewind")} onBack={leave} trailing={<></>} />
      <VStack className="page rewind-start" gap={6} data-testid="rewind.start">
        {!state ? (
          connection.error || stateError ? <ErrorNotice error={connection.error || stateError} retry={connection.retry} /> : <Loading />
        ) : (
          <RewindStartForm
            key={account}
            account={account}
            state={state}
            leave={leave}
            started={started}
          />
        )}
      </VStack>
    </>
  );
}

function RewindStartForm({
  account,
  state,
  leave,
  started,
}: {
  account: string;
  state: DesktopRewindState;
  leave: () => void;
  started: { current: boolean };
}) {
  const bridge = window.impoDesktop!;
  const { update } = useDesktopRewind();
  const pageWork = usePageWork();
  const [memory] = useState(() => readRewindStart(rewindStartStorage(), account));
  const firstTime = !memory.consent;
  const [hours, choose] = useState<RewindHours>(() => rewindStartDefaults({ lastHours: memory.hours }).hours);
  const [locale, setLocale] = useState(memory.locale ?? interfaceLanguage());
  const [submitting, setSubmitting] = useState(false);
  const busy = submitting || state.status !== "idle";
  const enabling = state.noteAccess?.enabling && state.noteAccess.availability === "ready";
  const [error, setError] = useState<unknown>();
  const needsScreen = state.permissions.screen !== "granted" && state.status === "idle";
  async function start() {
    if (busy || enabling || started.current) return;
    started.current = true;
    const current = pageWork();
    setSubmitting(true);
    setError(undefined);
    try {
      update(await bridge.rewindStart({ account, hours, locale }));
      writeRewindStart(rewindStartStorage(), account, { hours, locale, consent: true });
    } catch (failure) {
      started.current = false;
      setError(bridgeError(failure));
      setSubmitting(false);
      return;
    }
    if (current()) leave();
  }
  async function allow(kind: "screen" | "microphone") {
    setError(undefined);
    try {
      await bridge.permission(kind);
      update(await bridge.rewindState());
    } catch (failure) {
      setError(bridgeError(failure));
    }
  }
  return (
    <>
      <VStack gap={5} data-testid="listening.introduction">
          <RewindMark size={42} />
          <h2 className="page-title">{t("rewindStart.keepWordsThatMatter")}</h2>
          <HStack className="surface" gap={3} vAlign="start">
            <ShieldCheck className="row-icon" strokeWidth={1.5} aria-hidden="true" />
            <p>
              {t("localRewind.privacy")}
            </p>
          </HStack>
      </VStack>
      <VStack gap={3} data-testid="listening.length">
        <h3 className="rewind-choices-label" id="rewind-start-length">
          {t("rewindStart.rewind")}
        </h3>
        <HStack gap={2} wrap="wrap" vAlign="center" role="group" aria-labelledby="rewind-start-length">
          {desktopRewindHours.map((length) => (
            <Button
              key={length}
              label={rewindLengthLabel(length)}
              variant={length === hours ? "primary" : "secondary"}
              aria-pressed={length === hours}
              isDisabled={busy}
              data-testid={`echo.length.${length}h`}
              onClick={() => choose(length)}
            />
          ))}
        </HStack>
        <small className="note-hint">
          {t("localRewind.sources")}{" "}
          {rewindLengthCaption()}
        </small>
      </VStack>
      <NoteSettings start />
      <RewindLanguage account={account} locale={locale} choose={setLocale} disabled={busy} />
      {state.permissions.microphone !== "granted" && <VStack gap={2}>
        <p className="note-hint">{t("localRewind.microphone")}</p>
        {state.permissions.microphone === "unknown" && <Button label={t("desktopRewind.microphone")}
          variant="secondary" isDisabled={busy} onClick={() => void allow("microphone")} />}
      </VStack>}
      {firstTime && (
        <VStack gap={2}>
          <p className="note-hint">
            {t("rewindStart.beforeYouStartRewindConversation")}
          </p>
          <Link href="https://impo.ai/privacy/" isExternalLink isStandalone>
            {t("rewindStart.privacyPolicy")}
          </Link>
        </VStack>
      )}
      {needsScreen && (
        <HStack gap={3} wrap="wrap" vAlign="center">
          <p className="status attention">
            {t("rewindStart.macAudioNeedsScreenRecording")}
            {state.permissions.screen === "denied" ? t("rewindStart.currentlyOff") : ""}.
          </p>
          <Button
            label={t("rewindStart.allowScreenRecording")}
            variant="secondary"
            size="sm"
            isDisabled={busy}
            onClick={() => void allow("screen")}
          />
        </HStack>
      )}
      {busy && (
        <p className="note-hint" role="status">
          {state.status === "idle" ? t("desktop.rewind.starting") : state.activity}
        </p>
      )}
      {!!error && <ErrorNotice error={error} />}
      <VStack className="action-group">
        <Button
          label={firstTime ? t("rewindStart.agreeStartRewind") : t("rewindStart.startRewind")}
          variant="primary"
          width="100%"
          icon={<RewindMark />}
          isLoading={busy}
          isDisabled={enabling}
          data-testid={firstTime ? "listening.agree" : "echo.confirm"}
          onClick={() => void start()}
        />
        <Button
          label={t("aIConsent.notNow")}
          variant="ghost"
          width="100%"
          isDisabled={busy}
          data-testid="listening.decline"
          onClick={leave}
        />
      </VStack>
    </>
  );
}
