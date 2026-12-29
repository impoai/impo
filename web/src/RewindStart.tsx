import { t } from "./i18n/runtime";
import { useEffect, useRef, useState } from "react";
import { Navigate, useLocation, useNavigate } from "react-router";
import { Link } from "@astryxdesign/core/Link";
import { ShieldCheck } from "lucide-react";
import type { DesktopRewindState } from "../../contracts/desktop";
import { desktopRewindHours } from "../../contracts/desktop";
import type { Profile } from "./api/types";
import { bridgeError, useDesktopRewind } from "./DesktopRewind";
import { useActiveOwner, useSwitchSpace } from "./FamilyContext";
import { rewindShortcutAction } from "./rewind-controls";
import { RewindAudioOptions, rewindAudioCopy } from "./RewindAudioChoice";
import { StripePlan } from "./StripePlan";
import { usePageWork } from "./page-activity";
import { usePersonalProfile, useSession } from "./session";
import {
  readRewindStart,
  rewindLengthAllowed,
  rewindLengthCaption,
  rewindLengthLabel,
  rewindStartDefaults,
  rewindStartStorage,
  writeRewindStart,
  type RewindStartChoice,
  type RewindHours,
} from "./rewind-start";
import {
  Button,
  Dialog,
  DialogBody,
  DialogHeader,
  ErrorNotice,
  HStack,
  Loading,
  RewindMark,
  TopBar,
  VStack,
} from "./ui";

export default function RewindStart() {
  const bridge = window.impoDesktop;
  const { state } = useDesktopRewind();
  const { cacheForOwner } = useActiveOwner();
  const profile = usePersonalProfile(true, cacheForOwner?.());
  const switchSpace = useSwitchSpace();
  const { account } = useSession();
  const navigate = useNavigate();
  const { key } = useLocation();
  const started = useRef(false);
  const leave = () => (key === "default" ? navigate("/rewind", { replace: true }) : navigate(-1));
  const live = !started.current && rewindShortcutAction(state?.status) === "live";
  useEffect(() => {
    if (live) switchSpace(undefined, () => navigate("/rewind", { replace: true }));
  }, [live, switchSpace, navigate]);
  if (!bridge?.rewindStart || (state && !state.available)) return <Navigate to="/rewind" replace />;
  if (live) return null;
  return (
    <>
      <TopBar title={t("rewindStart.startRewind")} onBack={leave} trailing={<></>} />
      <VStack className="page rewind-start" gap={6} data-testid="rewind.start">
        {!state ? (
          <Loading />
        ) : (
          <RewindStartForm
            key={account}
            account={account}
            profile={profile.data}
            state={state}
            leave={leave}
            starting={() => {
              started.current = true;
            }}
          />
        )}
      </VStack>
    </>
  );
}

function RewindStartForm({
  account,
  profile,
  state,
  leave,
  starting,
}: {
  account: string;
  profile: Profile | undefined;
  state: DesktopRewindState;
  leave: () => void;
  starting: () => void;
}) {
  const bridge = window.impoDesktop!;
  const { update } = useDesktopRewind();
  const pageWork = usePageWork();
  const pro = profile?.plan?.tier === "pro";
  const [memory] = useState(() => readRewindStart(rewindStartStorage(), account));
  const firstTime = !memory.consent;
  const [picked, setChoice] = useState<RewindStartChoice>();
  const choice = picked ?? rewindStartDefaults({ lastHours: memory.hours, pro, audio: profile?.rewindAudio ?? memory.audio });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [paywall, setPaywall] = useState(false);
  const needsScreen = state.permissions.screen !== "granted" && state.status === "idle";
  const choose = (hours: RewindHours) => {
    if (!rewindLengthAllowed(hours, pro)) setPaywall(true);
    else setChoice({ ...choice, hours });
  };
  async function start() {
    const current = pageWork();
    setBusy(true);
    setError(undefined);
    writeRewindStart(rewindStartStorage(), account, { ...choice, consent: true });
    try {
      starting();
      update(await bridge.rewindStart({ hours: choice.hours, audioChoice: choice.audio }));
    } catch (failure) {
      setError(bridgeError(failure));
      setBusy(false);
      return;
    }
    if (current()) leave();
  }
  async function allowScreen() {
    setError(undefined);
    try {
      await bridge.permission("screen");
      update(await bridge.rewindState());
    } catch (failure) {
      setError(bridgeError(failure));
    }
  }
  return (
    <>
      {firstTime && (
        <VStack gap={5} data-testid="listening.introduction">
          <RewindMark size={42} />
          <h2 className="page-title">{t("rewindStart.keepWordsThatMatter")}</h2>
          <HStack className="surface" gap={3} vAlign="start">
            <ShieldCheck className="row-icon" strokeWidth={1.5} aria-hidden="true" />
            <p>
              {t("rewindStart.audioSavedThisMacWhile")}
            </p>
          </HStack>
        </VStack>
      )}
      <VStack gap={3} data-testid="listening.length">
        <h3 className="rewind-choices-label" id="rewind-start-length">
          {t("rewindStart.rewind")}
        </h3>
        <HStack gap={2} wrap="wrap" vAlign="center" role="group" aria-labelledby="rewind-start-length">
          {desktopRewindHours.map((hours) => (
            <Button
              key={hours}
              label={rewindLengthLabel(hours, pro)}
              variant={hours === choice.hours ? "primary" : "secondary"}
              aria-pressed={hours === choice.hours}
              isDisabled={busy}
              data-testid={`echo.length.${hours}h`}
              onClick={() => choose(hours)}
            />
          ))}
        </HStack>
        <small className="note-hint">
          {t("rewindStart.recordsWhatPlaysThisMac")}{" "}
          {rewindLengthCaption(pro)}
        </small>
      </VStack>
      <VStack gap={3} data-testid="echo.audio">
        <h3 className="rewind-choices-label">{t("rewindStart.audio")}</h3>
        <VStack className="surface" gap={3}>
          <RewindAudioOptions
            value={choice.audio}
            onChange={(audio) => setChoice({ ...choice, audio })}
            isDisabled={busy}
          />
        </VStack>
        <small className="note-hint">{rewindAudioCopy.body}</small>
      </VStack>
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
            onClick={() => void allowScreen()}
          />
        </HStack>
      )}
      {busy && !!state.activity && (
        <p className="note-hint" role="status">
          {state.activity}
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
      {paywall && (
        <Dialog isOpen width={480} onOpenChange={setPaywall}>
          <DialogHeader title={t("settings.impoPro")} onOpenChange={setPaywall} />
          <DialogBody>
            <p>{t("rewindStart.rewindsLongerThanHourAre")}</p>
            <StripePlan plan={profile?.plan} />
          </DialogBody>
        </Dialog>
      )}
    </>
  );
}
