import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, Folder, MessageCircle } from "lucide-react";
import { Token } from "@astryxdesign/core/Token";
import {
  driveFile, driveKey, undoDriveVersion, validDriveName,
  type DriveFolder, type DriveItem,
} from "./api/drive";
import type { DeliveredFile } from "./api/types";
import { t } from "./i18n/runtime";
import { personalAgentName } from "./personal-agent";
import { useSession } from "./session";
import { ApiError } from "./api/client";
import { driveReadDenied, useDriveItem, useDriveItems } from "./drive-queries";
import { driveError, driveName, driveTitle, driveVersionAuthor, uniqueDriveItems } from "./drive-text";
import {
  Button, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice, HStack, Loading, TextInput, VStack,
} from "./ui";

export function DriveNameDialog({ name, create, document, close, save }: {
  name: string; create?: boolean; document?: boolean; close: () => void; save: (name: string) => void;
}) {
  const [draft, setDraft] = useState(name);
  const trimmed = validDriveName(draft);
  const valid = document && trimmed && !/\.(?:md|markdown|txt)$/i.test(trimmed)
    ? validDriveName(trimmed + ".md") : trimmed;
  const title = t(document ? "driveWriting.newDocument" : create ? "drive.newFolder" : "drive.rename");
  return <Dialog isOpen onOpenChange={(open) => !open && close()} purpose="form">
    <DialogHeader title={title} onOpenChange={(open) => !open && close()} />
    <VStack as="form" gap={0} onSubmit={(event) => {
      event.preventDefault();
      if (valid) save(valid);
    }}>
      <DialogBody>
        <TextInput label={t("drive.name")} value={draft} onChange={setDraft} hasAutoFocus width="100%" />
      </DialogBody>
      <DialogFooter>
        <Button label={t("settings.cancel")} onClick={close} variant="ghost" />
        <Button label={t(create || document ? "drive.create" : "settings.save")} type="submit" isDisabled={!valid} variant="primary" />
      </DialogFooter>
    </VStack>
  </Dialog>;
}

export type DriveUploadKind = "files" | "images" | "markdown";

export function driveUploadHelp(kind: DriveUploadKind) {
  return t(kind === "markdown" ? "drive.chooseMarkdown" : "drive.chooseFileSize");
}

export function DriveMoveDialog({ item, close, move }: {
  item: DriveItem; close: () => void; move: (parentId: string | null) => void;
}) {
  const { api } = useSession();
  const [path, setPath] = useState<DriveFolder[]>([]);
  const parent = path.at(-1);
  const parentId = parent?.id ?? null;
  const listing = useDriveItems(parentId, {});
  const denied = driveReadDenied(listing.error);
  const folders = denied ? [] : uniqueDriveItems(listing.data?.pages ?? [])
    .filter((folder) => folder.kind === "folder" && folder.id !== item.id);
  return <Dialog isOpen onOpenChange={(open) => !open && close()}>
    <DialogHeader title={parent ? driveName(parent) : driveTitle(!!api.owner)} subtitle={t("drive.moveName", { name: driveName(item) })}
      onOpenChange={(open) => !open && close()} />
    <DialogBody>
      {parent && <Button label={t("ui.back")} icon={<ArrowLeft />} variant="ghost" onClick={() => setPath((value) => value.slice(0, -1))} />}
      {listing.error && <ErrorNotice error={t("drive.loadFailed")} retry={() => void listing.refetch()} />}
      {!listing.data && !listing.error && <Loading />}
      {folders.map((folder) =>
        <Button key={folder.id} label={driveName(folder)} icon={folder.system ? <MessageCircle /> : <Folder />}
          variant="row" onClick={() => setPath((value) => [...value, folder])} />)}
      {!denied && listing.hasNextPage && <Button label={t("drive.loadMore")} isLoading={listing.isFetchingNextPage}
        onClick={() => void listing.fetchNextPage()} />}
    </DialogBody>
    <DialogFooter>
      <Button label={t("settings.cancel")} variant="ghost" onClick={close} />
      <Button label={t("drive.moveHere")} variant="primary" isDisabled={denied || parentId === item.parentId} onClick={() => move(parentId)} />
    </DialogFooter>
  </Dialog>;
}

export function DriveVersions({ item, visible, close, open }: {
  item: DriveItem; visible: boolean; close: () => void; open: (file: DeliveredFile) => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const detail = useDriveItem(item.id);
  const [notice, setNotice] = useState<string>();
  const restoring = useRef(false);
  const [busy, setBusy] = useState(false);
  const read = driveReadDenied(detail.error) ? undefined : detail.data;
  const current = read?.item.currentVersion;
  const missing = detail.error instanceof ApiError && detail.error.status === 404;
  useEffect(() => { if (missing) close(); }, [missing, close]);

  async function restore(fromVersionId: string) {
    if (!current || restoring.current) return;
    restoring.current = true;
    setBusy(true);
    setNotice(undefined);
    try {
      await undoDriveVersion(api, item.id, crypto.randomUUID(), current.id, fromVersionId);
    } catch (error) {
      if (!api.controller.signal.aborted) setNotice(driveError(error));
    } finally {
      try {
        if (!api.controller.signal.aborted) await cache.invalidateQueries({ queryKey: driveKey });
      } finally {
        restoring.current = false;
        setBusy(false);
      }
    }
  }

  return <Dialog isOpen={visible && !missing} onOpenChange={(open) => !open && close()}>
    <DialogHeader title={t("drive.versions")} subtitle={driveName(read?.item ?? item)} onOpenChange={(visible) => !visible && close()} />
    <DialogBody>
      {!!notice && <p className="muted" role="status">{notice}</p>}
      {detail.error && <ErrorNotice error={t("drive.loadFailed")} retry={() => void detail.refetch()} />}
      {!read && !detail.error && <Loading />}
      {read?.versions.map((version) => <VStack key={version.id} className="drive-version" gap={2}>
        <HStack gap={2} wrap="wrap" vAlign="center">
          <strong>{t("drive.versionNumber", { count: version.number })}</strong>
          {version.id === current?.id && <Token label={t("drive.current")} color="green" />}
        </HStack>
        <small className="muted">{driveVersionAuthor(version, personalAgentName())}</small>
        <HStack gap={2} wrap="wrap">
          <Button label={t("drive.open")} variant="secondary" onClick={() => open(driveFile(version))} />
          {version.baseVersionId && current && <Button label={t("drive.undo")} variant="ghost" isDisabled={busy}
            onClick={() => void restore(version.baseVersionId!)} />}
        </HStack>
      </VStack>)}
    </DialogBody>
    <DialogFooter><Button label={t("drive.done")} onClick={close} /></DialogFooter>
  </Dialog>;
}
