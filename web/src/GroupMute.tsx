import { useEffect, useId } from "react";
import { useQueryClient } from "@tanstack/react-query";
import type { Family } from "./family";
import { changeGroupMute, dismissGroupMuteNotice, groupMuted, groupMuteNotice, useGroupMutes } from "./group-mute";
import { t } from "./i18n/runtime";
import { useAccountUnread, useRefreshReadState } from "./read-state";
import { spaceOf } from "./read-state-logic";
import { useSession } from "./session";
import { Switch, VStack } from "./ui";

const NOTICE_MS = 6000;

export function useGroupMute() {
  const { api } = useSession();
  const cache = useQueryClient();
  const refresh = useRefreshReadState();
  const mutes = useGroupMutes();
  const spaces = useAccountUnread()?.spaces ?? [];
  return {
    muted: (owner: string, known?: boolean) => groupMuted(spaceOf(spaces, owner) ?? { ownerId: owner, muted: known }, mutes),
    change: (owner: string, muted: boolean) => void changeGroupMute(api, owner, muted, () => {
      refresh();
      void cache.invalidateQueries({ queryKey: ["family", "family"] });
    }),
  };
}

export function GroupMuteSwitch({ family }: { family: Family }) {
  const mute = useGroupMute();
  const description = useId();
  return (
    <VStack gap={1}>
      <Switch
        label={t("groupMute.mute")}
        aria-describedby={description}
        value={mute.muted(family.id, family.muted)}
        onChange={(next) => mute.change(family.id, next)}
        data-testid="family.mute"
      />
      <small id={description} className="muted">{t("groupMute.detail")}</small>
    </VStack>
  );
}

export function GroupMuteNotice() {
  const { failed } = useGroupMutes();
  useEffect(() => {
    if (!failed) return;
    const timer = window.setTimeout(dismissGroupMuteNotice, NOTICE_MS);
    return () => window.clearTimeout(timer);
  }, [failed]);
  return failed ? <small role="status" className="reply-notice" data-testid="group.mute.failed">{groupMuteNotice()}</small> : null;
}
