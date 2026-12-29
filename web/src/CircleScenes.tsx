import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowUp, Check, RefreshCw, UserPlus } from "lucide-react";
import { getGroupTemplates, type GroupTemplate } from "./api/group-templates";
import { applyScene, circleSections, sceneDetail, sceneHelp, sceneId, sceneName, sceneOpeners, scenePicture, type CircleScene } from "./circle-scenes";
import { CircleSceneTile } from "./CircleSceneTile";
import type { ConversationFeed } from "./conversation-view";
import { familyErrorMessage, type FamilyRead } from "./family";
import { useActiveOwner, useRefreshFamily } from "./FamilyContext";
import { parseGroupPicture } from "./group-picture";
import { interfaceLanguage, t } from "./i18n/runtime";
import { useAccountRequests, useSession } from "./session";
import { ImpoHomeAvatar } from "./SpacesPage";
import { keepFamily } from "./spaces";
import { Button, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, Loading, VStack } from "./ui";

const noTemplates: readonly GroupTemplate[] = [];

export function useCircleTemplates(enabled = true): readonly GroupTemplate[] {
  const { api, cache } = useAccountRequests();
  const { data } = useQuery({
    queryKey: ["group-templates", interfaceLanguage()],
    queryFn: ({ signal }) => getGroupTemplates(api, signal),
    enabled, staleTime: 600_000, gcTime: Infinity,
  }, cache);
  return data?.templates ?? noTemplates;
}

const SceneWords = ({ scene }: { scene: CircleScene }) => (
  <span className="circle-scene-words">
    <b>{sceneName(scene)}</b>
    <small>{sceneDetail(scene)}</small>
  </span>
);

export function CircleSceneChoices({ chosen, choose }: { chosen: CircleScene; choose: (scene: CircleScene) => void }) {
  const sections = circleSections(useCircleTemplates());
  const card = (scene: CircleScene) => (
    <button key={sceneId(scene)} type="button" className="circle-scene-card" aria-pressed={sceneId(scene) === sceneId(chosen)} onClick={() => choose(scene)}
      data-testid={scene === "blank" ? "family.create.blank" : `family.create.template.${sceneId(scene)}`}>
      <CircleSceneTile scene={scene} size={46} />
      <SceneWords scene={scene} />
      {sceneId(scene) === sceneId(chosen) && <Check className="circle-scene-check" aria-hidden="true" />}
    </button>
  );
  return (
    <VStack gap={0} role="group" aria-label={t("circleScene.scenes")} className="circle-scenes">
      {card("blank")}
      {sections.map((section) => (
        <VStack key={section.id} gap={2} as="section" aria-label={section.title}>
          <h3>{section.title}</h3>
          <div className="circle-scene-grid">{section.scenes.map(card)}</div>
        </VStack>
      ))}
    </VStack>
  );
}

export function CircleWelcome({ scene, feed, boosted, ask, change, invite }: {
  scene: CircleScene;
  feed: ConversationFeed;
  boosted: boolean;
  ask: (text: string) => boolean;
  change: () => void;
  invite: () => void;
}) {
  const openers = sceneOpeners(scene);
  const [sent, setSent] = useState<readonly string[]>([]);
  const asked = useSyncExternalStore(feed.subscribe, () => {
    const { messages, entries } = feed.get();
    return openers.map((opener) => messages.some(({ role, text }) => role === "user" && text === opener) ||
      entries.some(({ local }) => local?.delivery.text === opener) ? "1" : "0").join("");
  });
  return (
    <VStack className="circle-welcome" gap={0} data-testid="chat.inviteRequired">
      <span className="circle-welcome-mark" aria-hidden="true"><ImpoHomeAvatar /><CircleSceneTile scene={scene} size={36} /></span>
      <h2 className="page-title">{t("circleScene.justYou")}</h2>
      <p>{sceneHelp(scene)}</p>
      {boosted && <p role="status" data-testid="group-create-boosted">{t("boost.created")}</p>}
      <h3>{t("circleScene.startWith")}</h3>
      <VStack gap={2}>
        {openers.map((opener, index) => {
          const done = asked[index] === "1" || sent.includes(opener);
          return (
            <button key={index} type="button" className="circle-opener" disabled={done} data-testid={`chat.circle.opener.${index}`}
              onClick={() => { if (ask(opener)) setSent((current) => [...current, opener]); }}>
              <span>{opener}</span>
              {done ? <Check aria-hidden="true" /> : <ArrowUp aria-hidden="true" />}
            </button>
          );
        })}
      </VStack>
      <HStack gap={2} wrap="wrap">
        <Button label={t("circleScene.change")} icon={<RefreshCw />} variant="ghost" onClick={change} data-testid="chat.circle.template" />
        <Button label={t("groupInvite.invitePeople")} icon={<UserPlus />} variant="ghost" onClick={invite} data-testid="family-invite" />
      </HStack>
    </VStack>
  );
}

export function CircleSceneDialog({ owner, name, current, close }: {
  owner: string;
  name: string;
  current: CircleScene;
  close: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const { keep } = useActiveOwner();
  const refresh = useRefreshFamily();
  const [choosing, setChoosing] = useState<CircleScene>();
  const [error, setError] = useState<string>();
  const list = useRef<HTMLDivElement>(null);
  const sections = circleSections(useCircleTemplates());
  const { signal } = api.controller;
  useEffect(() => list.current?.querySelector('[aria-current="true"]')?.scrollIntoView({ block: "center" }), []);
  async function choose(scene: CircleScene) {
    if (choosing) return;
    if (sceneId(scene) === sceneId(current)) return close();
    setChoosing(scene);
    setError(undefined);
    try {
      const changed = await applyScene(api, owner, {
        scene, previous: current, name: name === sceneName(current) ? sceneName(scene) : undefined, requestId: crypto.randomUUID(), signal,
      });
      const key = ["family", "family"];
      await cache.cancelQueries({ queryKey: key });
      signal.throwIfAborted();
      cache.setQueryData<FamilyRead>(key, (known) => known?.family?.id === changed.id ? { ...known, family: changed } : known);
      keep((state) => keepFamily(state, owner, { name: changed.name, picture: parseGroupPicture(changed.picture) ?? scenePicture(scene) }));
      void refresh();
      close();
    } catch (cause) {
      if (!signal.aborted) setError(familyErrorMessage(cause));
    } finally {
      setChoosing(undefined);
    }
  }
  const row = (scene: CircleScene) => (
    <button key={sceneId(scene)} type="button" className="circle-scene-row" aria-current={sceneId(scene) === sceneId(current) || undefined} disabled={!!choosing}
      onClick={() => void choose(scene)} data-testid={`chat.circle.template.${sceneId(scene)}`}>
      <CircleSceneTile scene={scene} size={44} />
      <SceneWords scene={scene} />
      {choosing === scene ? <Loading /> : sceneId(scene) === sceneId(current) && <Check aria-hidden="true" />}
    </button>
  );
  const dismiss = (open: boolean) => { if (!open && !choosing) close(); };
  return (
    <Dialog isOpen width={520} onOpenChange={dismiss} data-testid="chat.circle.templates">
      <DialogHeader title={t("circleScene.change")} subtitle={t("circleScene.changeDetail")} onOpenChange={dismiss} />
      <DialogBody>
        {error && <ErrorNotice error={error} />}
        <VStack ref={list} gap={0}>
          {row("blank")}
          {sections.map((section) => (
            <VStack key={section.id} gap={0} as="section" aria-label={section.title}>
              <h3 className="circle-scene-section">{section.title}</h3>
              {section.scenes.map(row)}
            </VStack>
          ))}
        </VStack>
      </DialogBody>
    </Dialog>
  );
}
