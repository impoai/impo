import { useEffect, useId, useMemo, useRef, useState, type DragEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useLocation, useNavigate, useParams } from "react-router";
import { ArrowRight, Download, EyeOff, FileCode, Folder, History, ImageIcon, Link2, MessageCircle, Pencil, Plus, RefreshCw, Sparkles, SquarePen, Trash2, Upload } from "lucide-react";
import { DropdownMenu, type DropdownMenuOption } from "@astryxdesign/core/DropdownMenu";
import { MoreMenu } from "@astryxdesign/core/MoreMenu";
import { Tab, TabList } from "@astryxdesign/core/TabList";
import { Token } from "@astryxdesign/core/Token";
import { ApiError } from "./api/client";
import {
  canHideDriveItem, changeDriveItem, createDriveItem, driveFile, driveFolderURL,
  driveItemKey, driveKey, driveSkillsKey, driveUploadId, hideDriveItem,
  type DriveFilter, type DriveFolder, type DriveItem, type DriveListing, type DriveSkills,
} from "./api/drive";
import { loadDeliveredFile, saveDeliveredFile } from "./chat-image-actions";
import { useBlobURL, useDeliveredImage, useFileStill } from "./DeliveredImageGallery";
import { isDeliveredImage } from "./delivered-images";
import { hasPage } from "./file-stills";
import { useNearScreen } from "./near-screen";
import { isVideoFile } from "./video-rules";
import { VideoMark } from "./ChatVideo";
import { FileTypeTile } from "./FileTypeTile";
import { DriveMoveDialog, DriveNameDialog, DriveVersions, type DriveUploadKind, driveUploadHelp } from "./DriveDialogs";
import { driveError, driveName, driveRowDetail, driveTitle, uniqueDriveItems } from "./drive-text";
import { driveItemLocation } from "./drive-link";
import { useDriveItem, useDriveItems, useDriveSkills, driveReadDenied } from "./drive-queries";
import { keepDrive, removeKeptDriveItem } from "./drive-kept";
import { useDriveUploads } from "./drive-uploads";
import { DrivePreview } from "./DrivePreview";
import { DriveEditor, driveEditorReference, driveWritingRow, useDriveChatDraft } from "./DriveWritingViews";
import { discardDriveDraft, driveUnsaved, type DriveEditorSeed, type DriveWriting } from "./drive-writing";
import { useDriveWriting } from "./drive-writing-view";
import { useFamilyMembers, useInFamily } from "./FamilyContext";
import { thumbnailSource } from "./image-preview";
import { t } from "./i18n/runtime";
import { spaceSettingsRoute } from "./wide-navigation";
import { personalAgentName } from "./personal-agent";
import { useSession } from "./session";
import { Button, ConfirmDialog, Empty, ErrorNotice, HStack, Loading, Page, VStack } from "./ui";
import type { DeliveredFile } from "./api/types";

type Filter = "all" | "photo" | "file" | { id: string; name: string };
type Edit = { kind: "new" | "document" } | { kind: "rename" | "move" | "hide" | "versions"; item: DriveItem };

function DriveIcon({ item }: { item: DriveItem }) {
  const file = item.currentVersion && driveFile(item.currentVersion);
  const element = useRef<HTMLDivElement>(null);
  const near = useNearScreen(element, 200, item.kind === "file");
  const video = !!file && isVideoFile(file);
  const photo = file && !video && isDeliveredImage(file) && file.preview ? thumbnailSource(file) : undefined;
  const image = useDeliveredImage(photo ?? { fileId: "" }, !!photo && near);
  const still = useFileStill(file && (video || hasPage(file)) ? file : undefined, near);
  const photoURL = useBlobURL(image.data);
  const url = photoURL ?? still.image;
  if (item.kind === "file" && !url && !still.video) return <VStack ref={element} as="span"><FileTypeTile name={item.name} mediaType={file?.mediaType} /></VStack>;
  const Icon = item.system ? MessageCircle : Folder;
  return <VStack ref={element} as="span" className="drive-icon" aria-hidden="true" hAlign="center" vAlign="center">
    {url ? <img src={url} alt="" /> : still.video ? <video src={`${still.video}#t=0.001`} muted playsInline preload="metadata" tabIndex={-1} /> : <Icon size={20} strokeWidth={1.6} />}
    {(url || still.video) && video && <VideoMark compact />}
  </VStack>;
}

function DriveRow({ item, agent, open, actions, focused, busy, skill, show, download, writing, ask, comment }: {
  item: DriveItem; agent: string; open: () => void; actions: (choice: Edit) => void; focused: boolean; busy: boolean;
  skill?: { command: string; description: string };
  show?: () => void;
  download?: () => void;
  writing?: string;
  ask?: { label: string; run: () => void };
  comment?: () => void;
}) {
  const name = skill?.command ?? driveName(item);
  const menu: DropdownMenuOption[] = item.system ? [] : [
    ...(ask ? [{ label: ask.label, icon: <Sparkles />, onClick: ask.run }] : []),
    ...(comment ? [{ label: t("driveWriting.comment"), icon: <MessageCircle />, onClick: comment }] : []),
    ...(item.kind === "file" ? [{ label: t("drive.versions"), icon: <History />, onClick: () => actions({ kind: "versions", item }) }] : []),
    { label: t("drive.rename"), icon: <Pencil />, onClick: () => actions({ kind: "rename", item }) },
    { label: t("drive.move"), icon: <ArrowRight />, onClick: () => actions({ kind: "move", item }) },
    ...(canHideDriveItem(item) ? [{ label: t("drive.hide"), icon: <EyeOff />, onClick: () => actions({ kind: "hide", item }) }] : []),
  ];
  if (show) menu.push({ label: t("drive.showInFiles"), icon: <Folder />, onClick: show });
  if (download) menu.push({ label: t("content.download"), icon: <Download />, onClick: download });
  const detail = skill ? skill.description : driveRowDetail(item, agent);
  const button = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (focused) button.current?.scrollIntoView({ block: "nearest" });
  }, [focused]);
  return <HStack as="li" className="drive-list-row" gap={2} vAlign="center" data-focused={focused || undefined}>
    <Button ref={button} label={name} variant="row" width="100%" onClick={open}>
      <HStack as="span" gap={3} vAlign="center" className="drive-row-content">
        {skill ? <FileTypeTile name={item.name} mediaType="text/markdown" /> : <DriveIcon item={item} />}
        <VStack as="span" gap={1} className="drive-row-text">
          <strong>{name}</strong>
          {detail && <small className="muted">{detail}</small>}
          {writing && <small className="muted">{writing}</small>}
        </VStack>
      </HStack>
    </Button>
    {!!menu.length && <MoreMenu items={menu} variant="toolbar" label={t("drive.itemActions", { name })} isDisabled={busy} />}
  </HStack>;
}

function DriveLocation({ folderId }: { folderId: string | null }) {
  const { api } = useSession();
  const { store, entries } = useDriveWriting();
  const cache = useQueryClient();
  const navigate = useNavigate();
  const towardChat = useDriveChatDraft(() => undefined);
  const location = useLocation();
  const search = new URLSearchParams(location.search);
  const skillsTab = search.get("tab") === "skills";
  const panelId = useId();
  const focus = skillsTab ? null : search.get("item");
  const sentinel = useRef<HTMLButtonElement>(null);
  const statePath = location.state?.drivePath as DriveFolder[] | undefined;
  const fromDriveLink = !skillsTab && location.state?.fromDriveLink === true;
  const folder = useDriveItem(skillsTab ? undefined : folderId ?? undefined);
  const skills = useDriveSkills(skillsTab);
  const folderPath = folder.data?.item.kind === "folder"
    ? [...folder.data.path, folder.data.item]
    : statePath?.at(-1)?.id === folderId ? statePath : undefined;
  const [selectedFilter, setSelectedFilter] = useState<{ parentId: string | null; value: Filter }>();
  const filter = selectedFilter?.parentId === folderId ? selectedFilter.value : "all";
  const setFilter = (value: Filter) => setSelectedFilter({ parentId: folderId, value });
  const [notice, setNotice] = useState<string>();
  const [edit, setEdit] = useState<Edit>();
  const [preview, setPreview] = useState<{ file: DeliveredFile; item?: DriveItem; photos?: DeliveredFile[] }>();
  const [editing, setEditing] = useState<DriveEditorSeed>();
  const [discarding, setDiscarding] = useState<DriveWriting>();
  const [drop, setDrop] = useState(false);
  const dragDepth = useRef(0);
  const pending = useRef(new Set<string>());
  const [busy, setBusy] = useState<ReadonlySet<string>>(new Set());
  const filters: DriveFilter = typeof filter === "object" ? { author: filter.id } :
    filter === "all" ? {} : { kind: filter };
  const listing = useDriveItems(folderId, filters, !skillsTab && !driveReadDenied(folder.error));
  const focused = useDriveItem(focus ?? undefined);
  const focusedUnavailable = driveReadDenied(focused.error);
  const focusDenied = fromDriveLink && focusedUnavailable;
  const movedFocus = fromDriveLink && !focusedUnavailable && focused.data && focused.data.item.parentId !== folderId
    ? focused.data
    : undefined;
  useEffect(() => {
    if (!movedFocus) return;
    navigate(driveItemLocation(movedFocus.item), {
      replace: true, state: { drivePath: movedFocus.path, fromDriveLink: true },
    });
  }, [movedFocus, navigate]);
  const focusedItem = filter === "all" && !focusedUnavailable && focused.data?.item.parentId === folderId
    ? focused.data.item
    : undefined;
  const items = useMemo(() => {
    const list = uniqueDriveItems(listing.data?.pages ?? []);
    if (focusDenied) return list.filter(({ id }) => id !== focus);
    return focusedItem && !list.some((item) => item.id === focusedItem.id) ? [focusedItem, ...list] : list;
  }, [focus, focusDenied, focusedItem, listing.data]);
  const members = useFamilyMembers(!!api.owner && !skillsTab).data?.members;
  const people = new Map<string, string>();
  for (const row of members ?? [])
    if (row.status === "active" && row.person?.userId) people.set(row.person.userId, row.person.name);
  for (const { createdBy } of items)
    if (createdBy?.userId && createdBy.name) people.set(createdBy.userId, createdBy.name);
  if (typeof filter === "object") people.set(filter.id, filter.name);

  const photos = items.flatMap((item) => {
    const file = item.currentVersion && driveFile(item.currentVersion, item.name);
    return file && isDeliveredImage(file) ? [file] : [];
  });
  const refresh = () => { void cache.invalidateQueries({ queryKey: driveKey }); };
  const uploads = useDriveUploads();
  const startUpload = (files: File[], parentId: string | null, fileKind: DriveUploadKind) =>
    setNotice(uploads.upload(files, parentId, fileKind) ? undefined : driveUploadHelp(fileKind));
  const download = useMutation({
    mutationFn: async (file: DeliveredFile) => {
      const blob = await loadDeliveredFile(api, file);
      api.controller.signal.throwIfAborted();
      saveDeliveredFile(blob, file.name);
    },
    onMutate: () => setNotice(undefined),
    onError: (_error, file) => {
      if (!api.controller.signal.aborted) setNotice(t("drive.openFailed", { name: file.name }));
    },
  });
  useEffect(() => {
    setEdit(undefined);
    setPreview(undefined);
    setNotice(undefined);
    dragDepth.current = 0;
    setDrop(false);
  }, [folderId, skillsTab]);
  const blocked = skillsTab ? driveReadDenied(skills.error) :
    driveReadDenied(folder.error) || driveReadDenied(listing.error) || (!!folder.data && folder.data.item.kind !== "folder");
  const uploadParent = skillsTab ? skills.data?.folder.id : folderId;
  const canUpload = !blocked && uploadParent !== undefined;
  const skillRows = skills.data?.skills ?? [];
  const { data: pages, fetchNextPage, hasNextPage, isFetching, error: listingError } = listing;
  useEffect(() => {
    if (skillsTab || !sentinel.current || blocked || !hasNextPage || isFetching || listingError || typeof IntersectionObserver === "undefined") return;
    const observer = new IntersectionObserver(([entry]) => {
      if (entry.isIntersecting) {
        observer.disconnect();
        void fetchNextPage();
      }
    }, { rootMargin: "120px" });
    observer.observe(sentinel.current);
    return () => observer.disconnect();
  }, [blocked, fetchNextPage, hasNextPage, isFetching, listingError, pages, skillsTab]);

  function back() {
    if (skillsTab && folderId) { selectTab("files"); return; }
    if (!folderId) { navigate("/more"); return; }
    const parentPath = folderPath?.slice(0, -1) ?? [];
    navigate(driveFolderURL(parentPath.at(-1)?.id), { state: { drivePath: parentPath } });
  }

  function selectTab(tab: string) {
    if (tab === "skills") search.set("tab", "skills");
    else search.delete("tab");
    navigate({ pathname: location.pathname, search: search.toString() }, { replace: true, state: location.state });
  }

  function newSkill() {
    navigate("/", { state: { draft: t(api.owner ? "drive.newGroupSkillDraft" : "drive.newSkillDraft"), fromSkills: true } });
  }

  async function change(key: string, action: () => Promise<unknown>, remove?: string) {
    if (pending.current.has(key) || blocked) return;
    pending.current.add(key);
    setBusy(new Set(pending.current));
    setNotice(undefined);
    try {
      await action();
      if (api.controller.signal.aborted) return;
      if (remove) {
        await cache.cancelQueries({ queryKey: driveKey });
        if (api.controller.signal.aborted) return;
        for (const [queryKey, page] of cache.getQueriesData<{ pages: DriveListing[]; pageParams: unknown[] }>({ queryKey: [...driveKey, "list"] })) {
          if (!page?.pages.some((entry) => entry.items.some((item) => item.id === remove))) continue;
          const pages = page.pages.map((entry) => ({ ...entry, items: entry.items.filter((item) => item.id !== remove) }));
          cache.setQueryData(queryKey, { ...page, pages });
          if (pages[0]) keepDrive(api.scope, JSON.stringify(queryKey), pages[0]);
        }
        removeKeptDriveItem(api.scope, remove);
        const skillsKey = driveSkillsKey(api.scope);
        const keptSkills = cache.getQueryData<DriveSkills>(skillsKey);
        if (keptSkills?.folder.id === remove || keptSkills?.folder.parentId === remove)
          cache.removeQueries({ queryKey: skillsKey, exact: true });
        else if (keptSkills?.skills.some(({ item }) => item.id === remove))
          cache.setQueryData<DriveSkills>(skillsKey, (data) => data && {
            ...data, skills: data.skills.filter(({ item }) => item.id !== remove),
          });
        cache.removeQueries({ queryKey: driveItemKey(remove), exact: true });
      }
    } catch (error) {
      if (!api.controller.signal.aborted) setNotice(driveError(error));
    } finally {
      pending.current.delete(key);
      if (!api.controller.signal.aborted) {
        setBusy(new Set(pending.current));
        refresh();
      }
    }
  }

  function open(item: DriveItem) {
    setNotice(undefined);
    if (item.kind === "folder")
      navigate(driveFolderURL(item.id), { state: { drivePath: [...(folderPath ?? []), item] } });
    else if (item.currentVersion)
      setPreview({ file: driveFile(item.currentVersion, item.name), item, photos });
  }

  function fileActions(item: DriveItem) {
    const file = item.currentVersion && driveFile(item.currentVersion, item.name);
    const reference = item.kind === "file" && file && !isDeliveredImage(file) ? driveEditorReference(item, writesByItem.get(item.id)) : undefined;
    return {
      busy: busy.has(item.id) || !!file && download.isPending && download.variables.fileId === file.fileId,
      ask: reference && { label: towardChat.ask, run: () => towardChat.open(reference, true) },
      comment: reference && towardChat.comment ? () => towardChat.open(reference, false) : undefined,
      show: item.kind === "file" && filter !== "all" ? () => {
        setSelectedFilter(undefined);
        navigate(driveItemLocation(item), { state: { fromDriveLink: true } });
      } : undefined,
      download: file ? () => download.mutate(file) : undefined,
    };
  }

  const writesByItem = new Map(entries.map((entry) => [entry.itemId, entry]));
  const pendingDocuments = filter === "all" || filter === "file" ? entries.filter((entry) =>
    !entry.base && entry.parentId === folderId && (entry.draft !== undefined || entry.pending)) : [];
  const hasFiles = (event: DragEvent) => event.dataTransfer.types.includes("Files");
  const picker = useRef<HTMLInputElement>(null);
  const [picking, setPicking] = useState<DriveUploadKind>("files");
  function choose(fileKind: DriveUploadKind) {
    const input = picker.current;
    if (!input) return;
    setPicking(fileKind);
    input.accept = fileKind === "images" ? "image/*" : fileKind === "markdown" ? ".md" : "";
    input.value = "";
    input.click();
  }
  async function uploadChosen(files: File[], fileKind: DriveUploadKind) {
    if (!files.length) return;
    setNotice(undefined);
    try {
      let destination = uploadParent;
      if (blocked) throw new Error(t("drive.loadFailed"));
      if (fileKind === "markdown" && destination === undefined && !skills.isPaused && navigator.onLine)
        destination = (await skills.refetch({ cancelRefetch: false })).data?.folder.id;
      if (destination === undefined) throw new Error(t("drive.skillsLoadFailed"));
      api.controller.signal.throwIfAborted();
      startUpload(files, destination, fileKind);
    } catch (failure) {
      if (!api.controller.signal.aborted) setNotice(failure instanceof Error ? failure.message : t("drive.loadFailed"));
    }
  }
  const addMenu = <DropdownMenu
    button={{ label: t("drive.add"), icon: <Plus />, isIconOnly: true, variant: "toolbar", isDisabled: blocked }}
    hasChevron={false}
    alignment="end"
    items={[
      { label: t("driveWriting.newDocument"), icon: <SquarePen />, isDisabled: !store, onClick: () => setEdit({ kind: "document" }) },
      { label: t("drive.newFolder"), icon: <Folder />, isDisabled: busy.has("new"), onClick: () => setEdit({ kind: "new" }) },
      { label: t("drive.uploadPhotos"), icon: <ImageIcon />, onClick: () => choose("images") },
      { label: t("drive.uploadFiles"), icon: <Upload />, onClick: () => choose("files") },
    ]}
  />;
  const skillsActions = <DropdownMenu
    button={{ label: t("drive.add"), icon: <Plus />, isIconOnly: true, variant: "toolbar" }}
    hasChevron={false}
    alignment="end"
    items={[
      { label: t("drive.newSkill"), icon: <SquarePen />, onClick: newSkill },
      { label: t("drive.upload"), icon: <Upload />, isDisabled: blocked, onClick: () => choose("markdown") },
    ]}
  />;
  const refreshButton = <Button label={t("connections.refresh")} isIconOnly icon={<RefreshCw />} variant="toolbar"
    isDisabled={skillsTab ? skills.isFetching : listing.isFetching}
    onClick={() => {
      if (skillsTab) void skills.refetch();
      else {
        if (folderId) void folder.refetch();
        void listing.refetch();
      }
    }} />;
  return <Page title={!skillsTab && folderPath?.at(-1) ? driveName(folderPath.at(-1)!) : driveTitle(!!api.owner)}
    onBack={folderId ? back : undefined} actions={<HStack gap={2} vAlign="center">{refreshButton}{skillsTab ? skillsActions : addMenu}</HStack>} trailing={null}>
    <input ref={picker} type="file" multiple hidden tabIndex={-1} aria-hidden="true"
      onChange={(event) => void uploadChosen(Array.from(event.currentTarget.files ?? []), picking)} />
    <TabList role="tablist" aria-label={driveTitle(!!api.owner)} value={skillsTab ? "skills" : "files"} onChange={selectTab} hasDivider>
      <Tab value="files" label={driveTitle(!!api.owner)} panelId={panelId} />
      <Tab value="skills" label={t("drive.skills")} panelId={panelId} />
    </TabList>
    {!folderId && !skillsTab && <HStack gap={2} vAlign="center" wrap="wrap">
      <Button label={t("circle.photos")} variant="secondary" icon={<ImageIcon />} onClick={() => navigate("/photos")} />
      {api.owner && <Button label={t("circle.links")} variant="secondary" icon={<Link2 />}
        onClick={() => navigate(spaceSettingsRoute("shares"))} />}
    </HStack>}
    <VStack gap={3} className="drive-content" role="tabpanel" id={panelId}
      aria-label={skillsTab ? t("drive.skills") : driveTitle(!!api.owner)} data-dragging={drop || undefined}
      onDragEnter={(event) => {
        if (!hasFiles(event)) return;
        event.preventDefault();
        dragDepth.current += 1;
        if (canUpload) setDrop(true);
      }}
      onDragOver={(event) => {
        if (!hasFiles(event)) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = canUpload ? "copy" : "none";
      }}
      onDragLeave={() => {
        dragDepth.current = Math.max(0, dragDepth.current - 1);
        if (!dragDepth.current) setDrop(false);
      }}
      onDrop={(event) => {
        if (!hasFiles(event)) return;
        event.preventDefault();
        dragDepth.current = 0;
        setDrop(false);
        if (canUpload) startUpload(Array.from(event.dataTransfer.files), uploadParent, skillsTab ? "markdown" : "files");
      }}>
      {!skillsTab && <HStack gap={2} wrap="wrap" role="group" aria-label={t("drive.filters")}>
        {(["all", "photo", "file"] as const).map((value) => (
          <Button key={value} label={t(value === "all" ? "drive.all" : value === "photo" ? "drive.photos" : "drive.filesOnly")}
            variant={filter === value ? "primary" : "secondary"} aria-pressed={filter === value} onClick={() => setFilter(value)} />
        ))}
        {!!api.owner && <DropdownMenu
          button={{
            label: typeof filter === "object" ? filter.name : t("drive.byPerson"),
            variant: typeof filter === "object" ? "primary" : "secondary",
            isDisabled: !people.size,
          }}
          hasChevron
          items={[...people].map(([id, name]) => ({ id, label: name, onClick: () => setFilter({ id, name }) }))}
        />}
      </HStack>}
      {drop && <p className="drive-drop-hint" role="status">{t("drive.dropFiles")}</p>}
      {!!uploads.count && <Token label={t("drive.uploading")} />}
      {notice && <p className="muted" role="status">{notice}</p>}
      {uploads.failed.map((job) => <VStack key={job.itemId} gap={1} className="drive-upload-failed">
        <strong>{job.attachment.file.name}</strong>
        <small role="alert" className="drive-upload-failed-line">{t("drive.uploadFailed")}</small>
        <HStack gap={2} wrap="wrap">
          <Button label={t("app.retry")} aria-label={t("composerAttachments.retryName", { name: job.attachment.file.name })}
            variant="secondary" isDisabled={blocked} onClick={() => uploads.retry(job)} />
          <Button label={t("drive.removeUpload")} variant="ghost" onClick={() => uploads.dismiss(job)} />
        </HStack>
      </VStack>)}
      {skillsTab ? <>
        {(skills.error || skills.isPaused && !skills.data) &&
          <ErrorNotice error={t("drive.skillsLoadFailed")} retry={() => void skills.refetch()} />}
        {!skills.data && !skills.error && !skills.isPaused && <Loading />}
        {!!skills.data && !skillRows.length && <VStack className="empty" gap={5} hAlign="start">
          <FileCode className="empty-icon" strokeWidth={1.5} aria-hidden="true" />
          <p>{t("drive.skillsEmptyHelp")}</p>
          <Button label={t("drive.newSkill")} variant="secondary" onClick={newSkill} />
        </VStack>}
        {!!skillRows.length && <VStack as="ul" gap={1} className="drive-list" aria-label={t("drive.skills")}>
          {skillRows.map(({ item, command, description }) => <DriveRow key={item.id} item={item} agent={personalAgentName()}
            {...fileActions(item)} writing={driveWritingRow(writesByItem.get(item.id), store)}
            focused={false} actions={setEdit} open={() => open(item)} skill={{ command, description }} />)}
        </VStack>}
      </> : <>
        {(listing.error || folder.error || blocked || listing.isPaused && !listing.data) && <ErrorNotice error={t(
          fromDriveLink && blocked ? "drive.fileNotFound" : "drive.loadFailed",
        )}
          retry={() => { if (folderId) void folder.refetch(); void listing.refetch(); }} />}
        {!blocked && focusDenied && <ErrorNotice error={t("drive.fileNotFound")} />}
        {!blocked && !listing.data && !listing.error && !listing.isPaused && <Loading />}
        {!blocked && listing.data && !items.length && !pendingDocuments.length && !listing.error &&
          <Empty title={t("drive.empty")} body={!folderId && filter === "all" ? t("drive.emptyHelp") : ""} />}
        {!blocked && !!(items.length || pendingDocuments.length) && <VStack as="ul" gap={1} className="drive-list" aria-label={driveTitle(!!api.owner)}>
          {pendingDocuments.filter((entry) => !items.some((item) => item.id === entry.itemId)).map((entry) => (
            <HStack as="li" className="drive-list-row" key={entry.id} vAlign="center" gap={2}>
              <Button label={entry.name} variant="row" width="100%" onClick={() =>
                setEditing({ entry, text: entry.draft ?? driveUnsaved(entry)?.text ?? "", after: entry.pending?.id })}>
                <HStack as="span" gap={3} vAlign="center" className="drive-row-content">
                  <FileTypeTile name={entry.name} />
                  <VStack as="span" gap={1} className="drive-row-text">
                    <strong>{entry.name}</strong>
                    <small className="muted">{driveWritingRow(entry, store)}</small>
                  </VStack>
                </HStack>
              </Button>
              <MoreMenu label={t("drive.itemActions", { name: entry.name })} variant="toolbar" items={[
                ...(entry.pending ? [{ label: t("app.tryAgain"), icon: <RefreshCw />, isDisabled: store?.isSending(entry),
                  onClick: () => void store?.retry(entry, false).catch((error) => setNotice(driveError(error))) }] : []),
                { label: t("driveWriting.discard"), icon: <Trash2 />, isDisabled: store?.isSending(entry), onClick: () => setDiscarding(entry) },
              ]} />
            </HStack>
          ))}
          {items.map((item) => <DriveRow key={item.id} item={item} agent={personalAgentName()}
            {...fileActions(item)}
            writing={driveWritingRow(writesByItem.get(item.id), store)}
            focused={item.id === focus} actions={setEdit} open={() => open(item)} />)}
        </VStack>}
        {!blocked && listing.hasNextPage && <Button ref={sentinel} label={t("drive.loadMore")} variant="secondary"
          isLoading={listing.isFetchingNextPage} onClick={() => void listing.fetchNextPage()} />}
      </>}
    </VStack>
    {edit?.kind === "document" && <DriveNameDialog name="" document close={() => setEdit(undefined)} save={(name) => {
      setEdit(undefined);
      const id = crypto.randomUUID();
      setEditing({ entry: { id, itemId: id, account: api.account, owner: api.owner?.toLowerCase() ?? "", name, parentId: folderId }, text: "" });
    }} />}
    {editing && store && <DriveEditor seed={editing} store={store} close={() => setEditing(undefined)} />}
    {discarding && store && <ConfirmDialog open onOpenChange={(open) => !open && setDiscarding(undefined)}
      title={t("driveWriting.discardText")} label={t("driveWriting.discard")} description={t("driveWriting.onlyHere")}
      action={() => store.change(discarding, (entry) => entry && discardDriveDraft(entry, true))} />}
    {edit?.kind === "new" && <DriveNameDialog name="" create close={() => setEdit(undefined)} save={(name) => {
      setEdit(undefined);
      void change("new", () => createDriveItem(api, { id: crypto.randomUUID(), kind: "folder", name, parentId: folderId }));
    }} />}
    {edit?.kind === "rename" && <DriveNameDialog name={edit.item.name} close={() => setEdit(undefined)} save={(name) => {
      const item = edit.item;
      setEdit(undefined);
      if (item.name !== name) void change(item.id, () => changeDriveItem(api, item.id, { name }));
    }} />}
    {edit?.kind === "move" && <DriveMoveDialog item={edit.item} close={() => setEdit(undefined)} move={(parentId) => {
      const item = edit.item;
      setEdit(undefined);
      void change(item.id, () => changeDriveItem(api, item.id, { parentId }), item.id);
    }} />}
    {edit?.kind === "hide" && <ConfirmDialog open onOpenChange={(open) => !open && setEdit(undefined)}
      title={t("drive.hideName", { name: driveName(edit.item) })} description={t("drive.hideHelp")} label={t("drive.hide")}
      action={async () => change(edit.item.id, () => hideDriveItem(api, edit.item.id), edit.item.id)} />}
    {edit?.kind === "versions" && <DriveVersions item={edit.item} visible={!preview}
      close={() => setEdit(undefined)} open={(file) => setPreview({ file })} />}
    {preview && <DrivePreview file={preview.file} item={preview.item} photos={preview.photos} close={() => setPreview(undefined)} />}
  </Page>;
}

function ShowDriveFile({ fileId }: { fileId: string }) {
  const navigate = useNavigate();
  const found = useDriveItems(null, { fileId });
  const matches = found.data?.pages[0]?.items;
  const match = matches?.find((item) => item.source === "chat") ?? matches?.[0];
  const detail = useDriveItem(match?.id);
  const final = detail.data;
  const denied = driveReadDenied(found.error) || driveReadDenied(detail.error);
  useEffect(() => {
    if (!denied && final?.item.kind === "file")
      navigate(driveItemLocation(final.item), {
        replace: true, state: { drivePath: final.path, fromDriveLink: true },
      });
  }, [denied, final, navigate]);
  const error = found.error ?? detail.error;
  const missing = error instanceof ApiError && error.status === 404 ||
    !error && (found.data && !match || final && final.item.kind !== "file");
  const failed = error || missing;
  const title = driveTitle(useInFamily());
  return <Page title={title} onBack={() => navigate(-1)} trailing={null}>
    {failed ? <ErrorNotice error={t(missing ? "drive.fileNotFound" : "drive.loadFailed")} retry={() => {
      void found.refetch();
      if (match) void detail.refetch();
    }} /> : <Loading />}
    {failed && <Button label={title} variant="secondary" onClick={() => navigate("/files", { replace: true })} />}
  </Page>;
}

function ShowChatFiles() {
  const navigate = useNavigate();
  const root = useDriveItems(null, {});
  const folder = root.data?.pages[0]?.items.find((item) => item.kind === "folder" && item.system === "chatFiles");
  const loaded = !!root.data;
  useEffect(() => {
    if (folder) navigate(driveFolderURL(folder.id), { replace: true });
    else if (loaded) navigate(driveFolderURL(), { replace: true });
  }, [folder, loaded, navigate]);
  return <Page title={driveTitle(useInFamily())} onBack={() => navigate(-1)} trailing={null}>
    {root.error ? <ErrorNotice error={t("drive.loadFailed")} retry={() => void root.refetch()} /> : <Loading />}
  </Page>;
}

export default function Drive() {
  const { folderId } = useParams();
  const { search } = useLocation();
  const params = new URLSearchParams(search);
  const file = params.get("file");
  if (!folderId && params.get("show") === "chatFiles") return <ShowChatFiles />;
  return !folderId && file && driveUploadId(file)
    ? <ShowDriveFile key={file} fileId={file} />
    : <DriveLocation folderId={folderId ?? null} />;
}
