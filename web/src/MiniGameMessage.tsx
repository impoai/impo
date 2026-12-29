import { godot } from "./godot";
import { GameCamera } from "../../vendor/game-runtime/web/game-camera";
import { gameHaptics } from "../../vendor/game-runtime/web/game-haptics";
import { isTrackingModel } from "../../vendor/game-runtime/web/tracking-engine";
import { gameInputs, trackingModel, type GameInputs } from "./tracking";
import { hostRuntime } from "./mini-game-host";
import { godotRuntime, modelMessageLimit, modelMessageStart, type GameRuntime } from "../../vendor/game-runtime/web/mini-game-runtime";
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { ArrowUpRight, Dice5, Play, Send } from "lucide-react";
import { ApiError, type ImpoClient } from "./api/client";
import { record } from "./api/types";
import { gamePermissions } from "./generated-ui-sandbox";
import { openGameStorage, storeMessageLimit, storeMessageStart, type GameStorage } from "./mini-game-storage";
import { interfaceLanguage, t } from "./i18n/runtime";
import { gameCard, type GameMessage } from "./in-app-links";
import { MessageURLAction } from "./MessageText";
import type { ToymixCard } from "./toymix-answer";
import { forgetToymixCard, openToymix, playsHere, toymixPage, useToymixCards } from "./toymix-cards";
import { sharedGames, toymixCaption, toymixLink, type ToymixLink } from "./toymix-shares";
import type { HistoryMessage } from "./timeline-rows";
import { agentSession, gameDevice, gameReading, hostCall, miniGameDocument, readGamePackage, readToymixGame, serviceUnavailable, type GameLaunch, type GameReading } from "./mini-game";
import { Button, ConfirmDialog, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, Loading, VStack } from "./ui";

export function GameAction({ message, group, open, disabled, toymix, children }: {
  message: HistoryMessage; group?: string; toymix: boolean; open: (launch: Omit<GameLaunch, "scope">) => void; disabled: boolean; children: ReactNode;
}) {
  const link = group && gameCard(message);
  if (link === "update") return <>{children}<small className="muted">{t("content.linkNeedsUpdate")}</small></>;
  if (!link && toymix) {
    const links = sharedGames(message).flatMap((share) => share.link ?? []);
    if (links.length) return <ToymixAction message={message} links={links} open={open}>{children}</ToymixAction>;
  }
  if (!group || !link || link.kind === "result") return children;
  return <GameCard link={link} group={group} text={message.text} disabled={disabled}
    play={() => open({ game: link.game, kind: link.kind, id: message.id })}>{children}</GameCard>;
}

function ToymixAction({ message, links, open, children }: {
  message: HistoryMessage; links: ToymixLink[]; open: (launch: Omit<GameLaunch, "scope">) => void; children: ReactNode;
}) {
  const cards = useToymixCards(links.map((link) => link.game));
  const visit = (link: ToymixLink) => {
    const card = cards.get(link.game);
    if (playsHere(link, card)) open({ game: link.game, kind: "toymix", id: message.id, url: card?.url });
    else openToymix(toymixPage(link, card));
  };
  const only = links.length === 1 ? links[0] : undefined;
  const card = only && cards.get(only.game);
  const caption = card && !message.mentions?.length && !message.addressedTo ? toymixCaption(message.text, card.game) : undefined;
  if (only && card && caption !== undefined) {
    const here = playsHere(only, card);
    const label = t(here ? "miniGame.play" : "circle.gameOpen");
    return <VStack gap={2} padding={3} className="game-message-card" onClick={() => visit(only)}>
      <GameCopy card={card} title={card.title}>
        <small dir="auto" style={{ whiteSpace: "pre-line" }}>
          {caption.split("\n").filter((line, i) => i || line.trim() !== card.title).join("\n") || t("circle.toymix")}
        </small>
        {here && <small className="muted">{t("miniGame.noAutoShare")}</small>}
      </GameCopy>
      <Button variant="primary" size="lg" width="100%" label={label} aria-label={`${label} · ${card.title}`}
        style={{ minHeight: "var(--impo-touch-target)" }} icon={here ? <Play /> : <ArrowUpRight />} onClick={(event) => {
          event.stopPropagation();
          visit(only);
        }} />
    </VStack>;
  }
  return <MessageURLAction.Provider value={(url) => {
    const link = toymixLink(url);
    if (!link || link.scored || !cards.has(link.game)) return false;
    visit(link);
    return true;
  }}>{children}</MessageURLAction.Provider>;
}

export const gameName = (game: string) => game === "five" ? t("circle.five") : game === "sketch" ? t("circle.draw") : undefined;

function GameCopy({ card, title, children }: { card?: ToymixCard; title?: string; children: ReactNode }) {
  return <HStack vAlign="center" gap={3}>
    <HStack className="game-cover" hAlign="center" vAlign="center" aria-hidden="true">
      {card?.cover ? <img src={card.cover} alt="" /> : <Dice5 />}
    </HStack>
    <VStack gap={1} className="game-message-copy">
      {title && <strong dir="auto">{title}</strong>}
      {children}
    </VStack>
  </HStack>;
}

function GameCard({ link, group, text = "", disabled, play, children }: {
  link: GameMessage & { title?: string }; group: string; text?: string; disabled: boolean; play: () => void; children: ReactNode;
}) {
  const card = useToymixCards([link.game]).get(link.game);
  const title = card?.title ?? link.title ?? gameName(link.game) ?? t("miniGame.title");
  const titled = text.toLocaleLowerCase().includes(title.toLocaleLowerCase());
  const quiet = link.kind === "score";
  const action = t(link.kind === "invite" ? "miniGame.join" : link.kind === "replay" ? "miniGame.inviteGroup" : "miniGame.play");
  return <VStack gap={2} padding={3} className="game-message-card">
    <GameCopy card={card} title={titled ? undefined : title}>
      {children}
      {quiet && <small className="muted">{t("miniGame.noAutoShare")}</small>}
    </GameCopy>
    {!quiet && <p>{t(link.kind === "replay" ? "miniGame.invite" : "miniGame.here", { group })}</p>}
    <Button variant="primary" size="lg" width="100%" label={action} aria-label={`${action} · ${title}`}
      style={{ minHeight: "var(--impo-touch-target)" }} icon={<Play />} isDisabled={disabled} onClick={(event) => {
        event.stopPropagation();
        play();
      }} />
  </VStack>;
}

type Props = { api: ImpoClient; launch: GameLaunch; close: () => void };

export function GameFrame({ api, launch, html, title, close, fail, finish, storage, saved, reading, inputs, runtime = 1 }: Props & {
  html: string; title: string; runtime?: GameRuntime; inputs?: GameInputs; reading?: GameReading; fail: (error: string) => void; finish: (score: number) => void;
  storage?: GameStorage; saved: (saved: boolean) => void;
}) {
  const frame = useRef<HTMLIFrameElement>(null);
  const [question, setQuestion] = useState<{ blocked: boolean; answer: (agreed: boolean) => void }>();
  useLayoutEffect(() => {
    const target = frame.current?.contentWindow;
    const room = launch.kind === "invite" || launch.kind === "replay";
    if (!target || (room && !api.owner) || launch.kind === "result" || api.scope !== launch.scope) return;
    const controller = new AbortController();
    const signal = controller.signal;
    const identity = room ? { game: launch.game, source: launch.id, chatVersion: 1, device: gameDevice(), session: crypto.randomUUID() } : undefined;
    let joining = false, finished = false, pending = 0, started = false, engineSent = false;
    const send = (value: object) => { if (!signal.aborted) target.postMessage(JSON.stringify(value), "*"); };
    const startup = window.setTimeout(() => { if (!started) fail(t("miniGame.failed")); }, runtime === godotRuntime ? 30000 : 15000);
    const haptics = gameHaptics();
    const tracking = inputs?.tracking?.kind;
    const camera = inputs?.camera ? new GameCamera({
      send,
      picture: (picture) => { if (!signal.aborted) target.postMessage(picture, "*", [picture.pixels]); },
      ask: (ended) => new Promise((resolve) => {
        const answer = (agreed: boolean) => { setQuestion(undefined); resolve(agreed); };
        ended.addEventListener("abort", () => answer(false), { once: true });
        setQuestion({ blocked: false, answer });
      }),
      refused: () => setQuestion({ blocked: true, answer: () => setQuestion(undefined) }),
    }) : undefined;
    const visibility = () => {
      if (document.hidden) { haptics.stop(); camera?.close(); }
      send({ t: document.hidden ? "pause" : "resume" });
    };
    const leave = () => {
      if (!identity || !joining) return;
      void api.mutate("/mini-games/room", { ...identity, action: "leave", revision: 0, cursor: 0, data: [] }).catch(() => {});
    };
    const receive = async (event: MessageEvent) => {
      if (signal.aborted || finished || event.source !== target || event.origin !== "null" ||
          typeof event.data !== "string" || event.data.length > (event.data.startsWith(storeMessageStart) ? storeMessageLimit : event.data.startsWith(modelMessageStart) ? modelMessageLimit : 65536)) return;
      let body;
      try { body = record(JSON.parse(event.data)); } catch { return; }
      if (!body) return;
      if (body.t === "store") {
        if (storage && !room && api.scope === launch.scope && !api.controller.signal.aborted &&
            !await storage.change(body) && !signal.aborted) saved(false);
        return;
      }
      if (body.t === "started") { started = true; window.clearTimeout(startup); visibility(); return; }
      if (body.t === "engine") {
        if (runtime !== godotRuntime || engineSent) return;
        engineSent = true;
        try {
          const { wasm } = await godot();
          if (!signal.aborted) target.postMessage({ t: "engine", wasm }, "*");
        } catch { if (!signal.aborted) fail(t("miniGame.failed")); }
        return;
      }
      if (body.t === "model") {
        const { name } = body;
        if (tracking && isTrackingModel(tracking, name)) void trackingModel(name).then((bytes) => {
          if (!signal.aborted) target.postMessage({ t: "model", name, bytes }, "*");
        }, () => {});
        return;
      }
      if (body.t === "cameraNext") { camera?.next(body.key); return; }
      if (body.t === "camera") { if (body.on !== true) camera?.close(body.key); return; }
      if (body.t === "vibrate") { if (started) haptics.play(body.type); return; }
      if (body.t === "exit") { close(); return; }
      if (body.t === "error") { fail(t("miniGame.failed")); return; }
      if (body.t !== "service" || typeof body.key !== "number" || !Number.isSafeInteger(body.key)) return;
      const key = body.key;
      const reply = (value: unknown) => send({ t: "reply", key, value });
      if (body.name === "createCamera") {
        if (!camera || !started || document.hidden) send({ t: "reply", key, value: null, error: "unavailable" });
        else void camera.open(key, record(body.params)?.facing);
        return;
      }
      if (body.name === "plugin:playerActions") { reply({ actions: [] }); return; }
      if (body.name === "plugin:playerAction") { reply({ status: "unavailable" }); return; }
      if (body.name === "plugin:gameAI") {
        const params = record(body.params);
        if (pending >= 4 || room || api.owner || !reading ||
            !params || Object.keys(params).length !== 1 || typeof params.input !== "string" || params.input.length > reading.limit)
          return reply({ status: "unavailable" });
        pending++;
        try {
          reply(await api.mutate("/mini-games/ai", { version: 1, game: launch.game, sha256: reading.sha256, input: params.input }, "POST", signal));
        } catch { reply({ status: "unavailable" }); }
        finally { pending--; }
        return;
      }
      if (body.name === "plugin:llm") {
        const params = record(body.params);
        if (pending >= 4 || room || !reading || !params) return reply({ status: "unavailable" });
        pending++;
        try {
          reply(await api.forOwner(undefined).mutate("/mini-games/llm", { ...params, version: 1, game: launch.game, sha256: reading.sha256 }, "POST", signal));
        } catch { reply({ status: "unavailable" }); }
        finally { pending--; }
        return;
      }
      const call = hostCall(body.name, body.params, { id: launch.game, system: true, room, group: !!api.owner, runtime });
      if (call.action === "finish") {
        if (call.score === undefined) return reply({ status: "rejected" });
        finished = true;
        camera?.close();
        reply({ status: "ok" });
        send({ t: "pause" });
        finish(call.score);
        return;
      }
      if (call.action === "unavailable") return send({ t: "reply", key, value: null, error: serviceUnavailable });
      if (call.action === "retry") return reply({ status: "retry" });
      if (call.action === "agentSession") {
        if (pending >= 4) return reply({ status: "unavailable" });
        pending++;
        try {
          const value = await agentSession(launch.game, (request) => api.mutate("/mini-games/agent", request, "POST", signal),
            api.owner && launch.kind !== "toymix" ? launch.id : undefined);
          if (!signal.aborted) reply(value);
        } finally { pending--; }
        return;
      }
      const { command } = call;
      if (pending >= 4) return reply({ status: "retry" });
      pending++;
      if (command.action === "join") joining = true;
      try {
        const result = await api.mutate("/mini-games/room", { ...identity, ...command }, "POST",
          command.action === "join" ? undefined : signal);
        if (signal.aborted && command.action === "join") leave();
        else reply(result);
      } catch (error) {
        if (signal.aborted) return;
        if (error instanceof ApiError && [401, 403, 404, 409, 410].includes(error.status)) fail(error.message);
        else reply({ status: "retry" });
      } finally { pending--; }
    };
    window.addEventListener("message", receive);
    document.addEventListener("visibilitychange", visibility);
    return () => {
      window.removeEventListener("message", receive);
      document.removeEventListener("visibilitychange", visibility);
      window.clearTimeout(startup);
      haptics.stop();
      camera?.close();
      controller.abort();
      leave();
    };
  }, [api, launch, close, fail, finish, storage, saved, reading, inputs, runtime]);
  return <>
    <iframe ref={frame} title={title} sandbox="allow-scripts" allow={gamePermissions}
      referrerPolicy="no-referrer" srcDoc={html} className="mini-game-frame" />
    {question && <ConfirmDialog open native={false} destructive={false}
      title={question.blocked ? t("miniGame.cameraOff") : t("miniGame.cameraTitle", { game: title })}
      description={question.blocked ? t("miniGame.cameraOffBody", { game: title }) : t("miniGame.cameraBody")}
      label={t(question.blocked ? "miniGame.cameraClose" : "miniGame.cameraUse")} cancelLabel={t("miniGame.cameraLater")}
      onOpenChange={(open) => { if (!open) question.answer(false); }} action={async () => question.answer(true)} />}
  </>;
}

export function MiniGameDialog({ api, launch, group, close }: Props & { group: string }) {
  const [loaded, setLoaded] = useState<{ title: string; html: string; runtime: GameRuntime; inputs: GameInputs; reading?: GameReading; storage?: GameStorage }>();
  const [saved, setSaved] = useState(true);
  const [problem, setProblem] = useState<string>();
  const [score, setScore] = useState<number>();
  const [retry, setRetry] = useState(0);
  const [sending, setSending] = useState(false);
  const [sent, setSent] = useState(false);
  const [sendError, setSendError] = useState(false);
  const receipt = useRef<string | undefined>(undefined);
  const [missing, setMissing] = useState(false);
  const cache = useQueryClient();
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    async function load() {
      try {
        if ((!api.owner && launch.kind !== "toymix") || api.scope !== launch.scope) return;
        const { kind } = launch;
        const [game, runtime] = await Promise.all([
          kind === "toymix" ? readToymixGame(api, launch.game, signal, interfaceLanguage()) :
            api.mutate("/mini-games/message-pack", { version: 1, messageId: launch.id }, "POST", signal)
              .then((response) => readGamePackage(response, { kind, game: launch.game }, interfaceLanguage(), hostRuntime)),
          import("../../vendor/game-runtime/minigames/runtime.js?raw"),
        ]);
        signal.throwIfAborted();
        if (game === "update") { setProblem(t("content.linkNeedsUpdate")); return; }
        const [engine, inputs] = await Promise.all([game.runtime === godotRuntime ? godot() : undefined, gameInputs(game)]);
        signal.throwIfAborted();
        const { storage, saves } = await openGameStorage(launch.scope, game, signal);
        signal.throwIfAborted();
        setLoaded({ title: game.title, storage, html: miniGameDocument(game, runtime.default, saves, engine, inputs), runtime: game.runtime, inputs, reading: gameReading(game) });
      } catch (error) {
        if (signal.aborted) return;
        if (launch.kind === "toymix" && error instanceof ApiError && error.status === 404) {
          forgetToymixCard(cache, launch.game);
          setMissing(true);
        }
        setProblem(error instanceof ApiError ? error.message : t("miniGame.failed"));
      }
    }
    void load();
    return () => controller.abort();
  }, [api, launch, retry, cache]);
  function restart() {
    setScore(undefined);
    setLoaded(undefined);
    setSaved(true);
    setProblem(undefined);
    setSendError(false);
    setSent(false);
    receipt.current = undefined;
    setRetry(n => n + 1);
  }
  async function sendScore() {
    if (score === undefined || sending || sent || !api.owner || api.scope !== launch.scope || launch.kind !== "score") return;
    setSending(true);
    setSendError(false);
    try {
      receipt.current ??= crypto.randomUUID();
      await api.mutate("/mini-games/share", {
        version: 1, source: launch.id, game: launch.game, clientMessageId: receipt.current, score,
      });
      setSent(true);
    } catch { setSendError(true); }
    finally { setSending(false); }
  }
  const onOpenChange = (open: boolean) => { if (!open && !sending) close(); };
  const playing = !!loaded && !problem && score === undefined;
  return <Dialog isOpen width={playing ? gameWidth : 480} maxHeight="96dvh" purpose="form" onOpenChange={onOpenChange}>
    <DialogHeader title={loaded?.title ?? t("miniGame.title")} onOpenChange={onOpenChange}
      subtitle={playing && !saved ? <span role="alert">{t("miniGame.notSaved")}</span> : playing && launch.kind === "score" ? t("miniGame.soloNotice", { group }) : undefined} />
    {problem ? <DialogBody>
      <ErrorNotice error={problem} retry={missing ? undefined : restart} />
      {launch.kind === "toymix" && <Button label={t("circle.gameOpen")} href={launch.url ?? "https://toymix.app/play/" + launch.game}
        target="_blank" rel="noreferrer noopener" />}
    </DialogBody>
      : !loaded ? <Loading label={t("miniGame.loading")} />
      : score === undefined ? <GameFrame api={api} launch={launch} title={loaded.title} html={loaded.html} runtime={loaded.runtime} inputs={loaded.inputs} reading={loaded.reading}
        storage={loaded.storage} saved={setSaved} close={close} fail={setProblem} finish={setScore} />
      : <GameResult score={score} sending={sending} showSkip={launch.kind === "score" && !sent && !sendError} close={close} restart={restart}>
        {launch.kind !== "score" ? null : sent ? <p role="status">{t("miniGame.sentTo", { group })}</p>
          : <Button label={t("miniGame.sendToNamedGroup", { group })} icon={<Send />} variant="secondary" size="lg"
              className="game-share" onClick={() => void sendScore()} isDisabled={sending} isLoading={sending} />}
        {sendError && <ErrorNotice error={t("miniGame.sendFailed")} />}
      </GameResult>}
  </Dialog>;
}

export function GameResult({ score, sending, showSkip, close, restart, children }: {
  score: number; sending: boolean; showSkip: boolean; close: () => void; restart: () => void; children: ReactNode;
}) {
  return <DialogBody className="game-result">
    <h2 role="status">{t("miniGame.score", { score })}</h2>
    {children}
    <HStack gap={2} wrap="wrap">
      <Button label={t("miniGame.again")} variant="primary" size="lg" className="game-result-action" onClick={restart} isDisabled={sending} />
      <Button label={t(showSkip ? "miniGame.skip" : "desktop.menu.close")} variant="ghost" size="lg"
        className="game-result-action" onClick={close} isDisabled={sending} />
    </HStack>
  </DialogBody>;
}

export const gameWidth = "min(94vw, 144dvh)";
