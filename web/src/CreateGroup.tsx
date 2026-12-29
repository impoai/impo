import { useRef, useState } from "react";
import { applyScene, circleName, sceneName, usesSceneName, type CircleDraft } from "./circle-scenes";
import { CircleSceneChoices } from "./CircleScenes";
import { CircleSceneTile } from "./CircleSceneTile";
import { NAME_LIMIT, familyErrorMessage, familyText, type Family } from "./family";
import { useRefreshFamily } from "./FamilyContext";
import { t } from "./i18n/runtime";
import { useAccountRequests, useSession } from "./session";
import { Button, ErrorNotice, HStack, TextInput, VStack } from "./ui";

export function CreateGroup({ onCreated, onCancel }: {
  onCreated: (family: Family) => void;
  onCancel?: () => void;
}) {
  const { api: { controller: { signal } } } = useSession();
  const { api } = useAccountRequests();
  const refresh = useRefreshFamily();
  const [draft, setDraft] = useState<CircleDraft>({ scene: "blank", typedName: "" });
  const [created, setCreated] = useState<Family>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [requestId] = useState(() => crypto.randomUUID());
  const pending = useRef(false);
  const automatic = usesSceneName(draft);
  const name = circleName(draft);

  async function create() {
    if (!name || pending.current) return;
    pending.current = true;
    setBusy(true);
    setError(undefined);
    let made = created;
    try {
      if (!made) {
        made = (await api.mutate<{ family: Family }>("/family", { name }, "POST", signal)).family;
        signal.throwIfAborted();
        setCreated(made);
        void refresh();
      }
      if (draft.scene !== "blank" || name !== made.name) {
        made = await applyScene(api, made.id, {
          scene: draft.scene, name: name === made.name ? undefined : name, requestId, signal,
        });
        signal.throwIfAborted();
      }
      onCreated(made);
    } catch (cause) {
      if (!signal.aborted) setError(made ? t("circleScene.setupFailed") : familyErrorMessage(cause));
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }

  return (
    <VStack gap={4} as="section" className="circle-create" aria-labelledby="family-create-title" data-testid="family-create">
      <VStack gap={2}>
        <h2 className="page-title" id="family-create-title">{t("circleScene.createTitle")}</h2>
        <p className="muted">{t("circleScene.createDetail")}</p>
      </VStack>
      <fieldset disabled={busy} className="circle-create-fields">
        <HStack className="surface circle-name-card" gap={3} vAlign="start">
          <CircleSceneTile scene={draft.scene} size={64} />
          <VStack gap={1} className="grow">
            <HStack gap={2} vAlign="center">
              <b className="grow" aria-hidden="true">{t("familySettings.groupName")}</b>
              {automatic && <small className="circle-auto-name">{t("circleScene.autoName")}</small>}
            </HStack>
            <TextInput label={t("familySettings.groupName")} isLabelHidden placeholder={sceneName(draft.scene)} width="100%" hasClear
              value={draft.typedName} isDisabled={busy} data-testid="family.name.field"
              onChange={(typed) => setDraft((current) => ({ ...current, typedName: [...typed].slice(0, NAME_LIMIT).join("") }))} />
            <small role={name ? undefined : "alert"}>{automatic ? t("circleScene.leaveEmpty", { name: sceneName(draft.scene) })
              : name ? t("circleScene.ownNameStays") : familyText.invalidName}</small>
          </VStack>
        </HStack>
        <CircleSceneChoices chosen={draft.scene} choose={(scene) => setDraft((current) => ({ ...current, scene }))} />
      </fieldset>
      <VStack className="circle-create-dock" gap={2}>
        {error && !busy && <ErrorNotice error={error} />}
        <HStack className="circle-create-bar" gap={2} vAlign="center">
          <CircleSceneTile scene={draft.scene} size={40} />
          <b className="grow">{name ?? draft.typedName}</b>
          {created ? <Button label={t("circleScene.skipSetup")} variant="ghost" isDisabled={busy} onClick={() => onCreated(created)}
            data-testid="family.setup.skip" />
            : onCancel && <Button label={t("settings.cancel")} variant="ghost" isDisabled={busy} onClick={onCancel} data-testid="family.create.cancel" />}
          <Button label={t(busy ? "familySettings.creating" : "circle.create")} variant="primary" isLoading={busy} isDisabled={busy || !name}
            onClick={() => void create()} data-testid="family-create-submit" />
        </HStack>
      </VStack>
    </VStack>
  );
}
