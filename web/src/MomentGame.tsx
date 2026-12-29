import { godot } from "./godot";
import { hostRuntime } from "./mini-game-host";
import { godotRuntime, type GameRuntime } from "../../vendor/game-runtime/web/mini-game-runtime";
import { useEffect, useMemo, useRef, useState } from "react";
import { Send } from "lucide-react";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import { ApiError, type ImpoClient } from "./api/client";
import { chatDeliveryClient } from "./api/chat-delivery";
import { useSpaceChoices } from "./FamilyContext";
import { interfaceLanguage, t } from "./i18n/runtime";
import { GameFrame, GameResult, gameWidth } from "./MiniGameMessage";
import { openGameStorage, type GameStorage } from "./mini-game-storage";
import { gameReading, miniGameDocument, readGamePackage, type GameLaunch, type GameReading } from "./mini-game";
import { gameInputs, type GameInputs } from "./tracking";
import { Button, Dialog, DialogBody, DialogHeader, ErrorNotice, Loading, Text } from "./ui";

export interface MomentGameLaunch {
  post: string;
  card: string;
  game: string;
  scope: string;
}

export interface MomentGroup {
  owner: string;
  name: string;
}

export function momentGroups(choices: readonly { owner?: string; title: string; inviteRequired?: boolean }[]): MomentGroup[] {
  return choices.flatMap((choice) => choice.owner && !choice.inviteRequired ? [{ owner: choice.owner, name: choice.title }] : []);
}

export function momentShareBody(launch: Pick<MomentGameLaunch, "post" | "card" | "game">, score: number, clientMessageId: string) {
  return { version: 1, clientMessageId, game: launch.game, score, moment: { post: launch.post, card: launch.card } };
}

export function MomentScoreSend({ groups, sending, sent, send }: {
  groups: MomentGroup[];
  sending?: string;
  sent: readonly string[];
  send: (group: MomentGroup) => void;
}) {
  if (!groups.length) return null;
  if (groups.length === 1) {
    const [group] = groups;
    return <Button label={t("miniGame.sendToNamedGroup", { group: group.name })} icon={<Send />} variant="secondary" size="lg" className="game-share"
      isLoading={sending === group.owner} isDisabled={!!sending || sent.includes(group.owner)} onClick={() => send(group)} />;
  }
  return <DropdownMenu
    button={{ label: t("miniGame.sendToGroup"), icon: <Send />, variant: "secondary", size: "lg", isLoading: !!sending, isDisabled: !!sending }}
    items={groups.map((group) => ({ label: group.name, isDisabled: sent.includes(group.owner), onClick: () => send(group) }))} />;
}

export function MomentGameDialog({ api, account, launch, close }: {
  api: ImpoClient;
  account: ImpoClient;
  launch: MomentGameLaunch;
  close: () => void;
}) {
  const groups = momentGroups(useSpaceChoices());
  const [loaded, setLoaded] = useState<{ title: string; html: string; runtime: GameRuntime; inputs: GameInputs; reading?: GameReading; storage?: GameStorage }>();
  const [saved, setSaved] = useState(true);
  const [problem, setProblem] = useState<string>();
  const [score, setScore] = useState<number>();
  const [retry, setRetry] = useState(0);
  const [sending, setSending] = useState<string>();
  const [sent, setSent] = useState<MomentGroup[]>([]);
  const [sendError, setSendError] = useState(false);
  const receipts = useRef(new Map<string, string>());
  const frameLaunch = useMemo<GameLaunch>(() => ({ id: launch.card, game: launch.game, kind: "score", scope: launch.scope }), [launch]);
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    async function load() {
      try {
        if (api.scope !== launch.scope) return;
        const [response, runtime] = await Promise.all([
          api.mutate("/mini-games/moment-pack", { version: 1, moment: { post: launch.post, card: launch.card } }, "POST", signal),
          import("../../vendor/game-runtime/minigames/runtime.js?raw"),
        ]);
        signal.throwIfAborted();
        const game = await readGamePackage(response, { game: launch.game, kind: "score" }, interfaceLanguage(), hostRuntime);
        signal.throwIfAborted();
        if (game === "update") { setProblem(t("content.linkNeedsUpdate")); return; }
        const [engine, inputs] = await Promise.all([game.runtime === godotRuntime ? godot() : undefined, gameInputs(game)]);
        signal.throwIfAborted();
        const { storage, saves } = await openGameStorage(launch.scope, game, signal);
        signal.throwIfAborted();
        setLoaded({ title: game.title, storage, html: miniGameDocument(game, runtime.default, saves, engine, inputs), runtime: game.runtime, inputs, reading: gameReading(game) });
      } catch (error) {
        if (!signal.aborted) setProblem(error instanceof ApiError ? error.message : t("miniGame.failed"));
      }
    }
    void load();
    return () => controller.abort();
  }, [api, launch, retry]);
  function restart() {
    setScore(undefined);
    setLoaded(undefined);
    setSaved(true);
    setProblem(undefined);
    setSendError(false);
    setSent([]);
    receipts.current.clear();
    setRetry((n) => n + 1);
  }
  async function send(group: MomentGroup) {
    if (score === undefined || sending || api.scope !== launch.scope) return;
    setSending(group.owner);
    setSendError(false);
    try {
      const id = receipts.current.get(group.owner) ?? crypto.randomUUID();
      receipts.current.set(group.owner, id);
      await chatDeliveryClient(account, group.owner).mutate("/mini-games/share", momentShareBody(launch, score, id));
      setSent((done) => [...done, group]);
    } catch { setSendError(true); }
    finally { setSending(undefined); }
  }
  const onOpenChange = (open: boolean) => { if (!open && !sending) close(); };
  const last = sent.at(-1);
  const playing = !!loaded && !problem && score === undefined;
  return <Dialog isOpen width={playing ? gameWidth : 480} maxHeight="96dvh" purpose="form" onOpenChange={onOpenChange} data-testid="moments-game-dialog">
    <DialogHeader title={loaded?.title ?? t("miniGame.title")} onOpenChange={onOpenChange}
      subtitle={playing && !saved ? <span role="alert">{t("miniGame.notSaved")}</span> : playing ? t("miniGame.noAutoShare") : undefined} />
    {problem ? <DialogBody><ErrorNotice error={problem} retry={restart} /></DialogBody>
      : !loaded ? <Loading label={t("miniGame.loading")} />
      : score === undefined ? <GameFrame api={api} launch={frameLaunch} title={loaded.title} html={loaded.html} runtime={loaded.runtime} inputs={loaded.inputs} reading={loaded.reading}
        storage={loaded.storage} saved={setSaved} close={close} fail={setProblem} finish={setScore} />
      : <GameResult score={score} sending={!!sending} showSkip={!last && !sendError && groups.length > 0} close={close} restart={restart}>
        <MomentScoreSend groups={groups} sending={sending} sent={sent.map((group) => group.owner)} send={(group) => void send(group)} />
        {last && <Text as="p" type="supporting" role="status">{t("miniGame.sentTo", { group: last.name })}</Text>}
        {sendError && <ErrorNotice error={t("miniGame.sendFailed")} />}
      </GameResult>}
  </Dialog>;
}
