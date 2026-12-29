import { GroupRulesList } from "./GroupRulesList";
import { t } from "./i18n/runtime";
import { gadgetLocationLabel } from "./gadget-location";

import { ConversationCallButton } from "./ConversationCallButton";
import { conversationCallTarget } from "./conversation-call";
import { gadgetBackTarget, gadgetPage } from "./gadget-navigation";
import {
  useActiveOwner,
  useContexts,
  useFamily,
  useFamilyEnabled,
  useInFamily,
  useOpenGroupWork,
  useSpaceLine,
} from "./FamilyContext";
import {
  moveGadgetError,
  switchFamilies,
} from "./family";
import { useState } from "react";
import {
  Navigate,
  useLocation,
  useNavigate,
  useParams,
  useSearchParams,
} from "react-router";
import { Banner } from "@astryxdesign/core/Banner";
import { MoreMenu } from "@astryxdesign/core/MoreMenu";
import { useQueryClient } from "@tanstack/react-query";
import {
  ArrowUpRight,
  MessageCircle,
  Pencil,
  Plus,
  AudioLines,
  RefreshCw,
  Smartphone,
  Trash2,
  Users,
  Waypoints,
} from "lucide-react";
import {
  Page,
  TopBar,
  PageHeading,
  Eyebrow,
  Row,
  VStack,
  HStack,
  Button,
  Loading,
  Empty,
  ErrorNotice,
  TextInput,
  Confirm,
  ConfirmDialog,
  Dialog,
  DialogBody,
  DialogHeader,
  humanStatus,
} from "./ui";
import {
  useGadgetInvites,
  useGadgetMembers,
  useGadgets,
  useSession,
} from "./session";
import {
  gadgetIsSetUp,
  gadgetOriginLabel,
  type Gadget,
  type GadgetInvite,
} from "./api/types";
import {
  gadgetShareLabel,
  inviteBody,
  inviteErrorMessage,
  inviteLine,
  leaveDescription,
  leaveTitle,
  memberAction,
  memberTitle,
  removeMemberDescription,
  removeMemberTitle,
  shareHelp,
  shareTitle,
} from "./gadget-sharing";
import Chat from "./Chat";
import GadgetLive from "./GadgetLive";
import { useAccountUnread } from "./read-state";
import { GadgetDiscovery } from "./GadgetDiscovery";
import { GroupWorkNotice } from "./GroupWorkNotice";
import { HeaderSpeaking } from "./HeaderSpeaking";
import { liveChatReturn } from "./live-choice";
import { macDesktop, useNativeConfirm } from "./desktop-chrome";

function connectionLabel(gadget: Gadget, stale = false) {
  return stale
    ? t("gadgets.connectionUnknown")
    : !gadget.nodeId
      ? t("gadgets.setupIncomplete")
      : gadget.online
        ? t("chat.connected")
        : t("gadgets.offline");
}

function Connection({
  gadget,
  stale = false,
}: {
  gadget: Gadget;
  stale?: boolean;
}) {
  const connected = !!gadget.nodeId && gadget.online && !stale;
  return (
    <span className={connected ? "status" : "status attention"}>
      {connectionLabel(gadget, stale)}
    </span>
  );
}

/** The gadget's tile: the API has no product imagery, so its glyph stands in. */
function GadgetTile({ large = false }: { large?: boolean }) {
  return (
    <span
      className={large ? "gadget-tile large" : "gadget-tile"}
      aria-hidden="true"
    >
      <Waypoints strokeWidth={1.4} />
    </span>
  );
}

export default function Gadgets() {
  const space = useSpaceLine();
  const query = useGadgets();
  const inFamily = useInFamily();
  const { pairingId } = useParams();
  const location = useLocation();
  const backTo = gadgetBackTarget(location.state);
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const gadget = query.data?.gadgets.find(
    (value) => value.pairingId === pairingId,
  );
  if (!pairingId && params.get("view") === "setup") return <GadgetSetup />;
  if (gadget)
    return (
      <GadgetDetail
        key={gadget.pairingId}
        gadget={gadget}
        stale={!!query.error || !!gadget.unread}
        refresh={() => void query.refetch()}
      />
    );
  const gadgets = query.data?.gadgets ?? [];
  const featured =
    gadgets.find((value) => value.nodeId && value.online) ?? gadgets[0];
  const featuredShare = featured && gadgetShareLabel(featured);
  const setUp = () => navigate("/gadgets?view=setup");
  return (
    <Page
      topTitle={t("app.gadgets")}
      onBack={pairingId ? () => navigate(backTo) : undefined}
      space={space}
      eyebrow={t("app.gadgets")}
      title={t("gadgets.spaceEachGadget")}
      description={t("gadgets.keepItsTaskConnectionCapabilities")}
    >
      {/* Gadget sharing lives in Personal (contracts/family.md, Gadgets). */}
      {!pairingId && <MovedNotice />}
      {!pairingId && !inFamily && <GadgetInvites />}
      {query.error ? <ErrorNotice error={query.error} retry={() => void query.refetch()} />
        : query.data?.incomplete && <ErrorNotice error={t("gadgets.listIncomplete")} retry={() => void query.refetch()} />}
      {query.isPending ? (
        <Loading label={t("gadgets.loadingGadgets")} />
      ) : !query.data || (pairingId && query.data.incomplete) ? null : pairingId ? (
        <Empty
          title={t("gadgets.gadgetNotFound")}
          body={t("gadgets.thisGadgetNoLongerConnected")}
        >
          <Button
            label={backTo === "/location" ? t("gadgets.backHome") : t("gadgets.backGadgets")}
            onClick={() => navigate(backTo)}
          />
        </Empty>
      ) : !featured ? (
        <VStack gap={5}>
          <h2>agent around you</h2>
          <p className="muted">
            {t("gadgets.gadgetSmallDeviceThatListens")}
          </p>
          <Button
            label={t("gadgets.setGadget")}
            icon={<Plus />}
            variant="primary"
            width="100%"
            onClick={setUp}
          />
          <Button
            label={t("gadgets.buildGadgetWithSdk")}
            icon={<ArrowUpRight />}
            variant="ghost"
            width="100%"
            onClick={() =>
              window.open("https://impo.ai/developers/", "_blank", "noopener")
            }
          />
          <GadgetDiscovery />
        </VStack>
      ) : (
        <VStack gap={4}>
          <ul className="gadget-list">
            <li className="surface gadget-card">
              <HStack gap={4} vAlign="center">
                <GadgetTile />
                <VStack gap={2} className="grow">
                  <Connection gadget={featured} stale={featured.unread} />
                  <h2>{featured.name}</h2>
                  {gadgetLocationLabel(featured.location) && <small>{gadgetLocationLabel(featured.location)}</small>}
                  <small>{gadgetOriginLabel(featured)}</small>
                  {featuredShare && <small>{featuredShare}</small>}
                </VStack>
              </HStack>
              <Button
                label={t("gadgets.openGadget")}
                icon={<ArrowUpRight />}
                variant="primary"
                width="100%"
                onClick={() => {
                  const page = gadgetPage(featured.pairingId);
                  navigate(page.pathname, { state: page.state });
                }}
              />
            </li>
            {gadgets
              .filter((value) => value !== featured)
              .map((value) => (
                <li key={value.pairingId}>
                  <Row
                    icon={Waypoints}
                    title={value.name}
                    detail={<>{[connectionLabel(value, value.unread), gadgetOriginLabel(value), gadgetShareLabel(value)].filter(Boolean).join(" · ")}
                      {gadgetLocationLabel(value.location) && <><br />{gadgetLocationLabel(value.location)}</>}</>}
                    onClick={() => {
                      const page = gadgetPage(value.pairingId);
                      navigate(page.pathname, { state: page.state });
                    }}
                  />
                </li>
              ))}
          </ul>
          <Button
            label={t("gadgets.setGadget")}
            icon={<Plus />}
            variant="secondary"
            width="100%"
            onClick={setUp}
          />
        </VStack>
      )}
    </Page>
  );
}

/**
 * Invites to use other people's gadgets, at the top of Gadgets (contracts/gadget-sharing.md).
 * Accepting or declining reads the gadgets and the invites again.
 */
function GadgetInvites() {
  const { api } = useSession();
  const cache = useQueryClient();
  const query = useGadgetInvites();
  const [answering, setAnswering] = useState<{ id: string; accept: boolean }>();
  const [error, setError] = useState<unknown>();
  const invites = query.data?.invites ?? [];
  if (!invites.length) return null;
  const respond = async (invite: GadgetInvite, accept: boolean) => {
    setAnswering({ id: invite.id, accept });
    setError(undefined);
    try {
      await api.mutate(
        `/gadgets/invites/${encodeURIComponent(invite.id)}/${accept ? "accept" : "decline"}`,
        {},
      );
    } catch (cause) {
      setError(cause);
    } finally {
      // An expired or withdrawn invite answers 404; reading again drops it too.
      await Promise.all([
        cache.invalidateQueries({ queryKey: ["/gadgets"] }),
        cache.invalidateQueries({ queryKey: ["/gadgets/invites"] }),
      ]);
      setAnswering(undefined);
    }
  };
  return (
    <VStack gap={3} as="section" aria-label={t("familySettings.invites")}>
      <Eyebrow>{t("familySettings.invites")}</Eyebrow>
      <ul className="gadget-list">
        {invites.map((invite) => (
          <li key={invite.id} className="surface gadget-card">
            <HStack gap={4} vAlign="center">
              <GadgetTile />
              <p className="grow">{inviteLine(invite)}</p>
            </HStack>
            <HStack gap={2} wrap="wrap">
              <Button
                label={t("familySettings.accept")}
                variant="primary"
                isLoading={answering?.id === invite.id && answering.accept}
                isDisabled={!!answering}
                onClick={() => void respond(invite, true)}
              />
              <Button
                label={t("familySettings.decline")}
                variant="secondary"
                isLoading={answering?.id === invite.id && !answering.accept}
                isDisabled={!!answering}
                onClick={() => void respond(invite, false)}
              />
            </HStack>
          </li>
        ))}
      </ul>
      {!!error && <ErrorNotice error={error} />}
    </VStack>
  );
}

/** Web and Desktop have no Bluetooth setup: they hand off to the iPhone app. */
function GadgetSetup() {
  const navigate = useNavigate();
  return (
    <Page
      topTitle={t("gadgets.setGadget")}
      eyebrow={t("gadgets.gadgetSetup")}
      title="agent around you"
      description={t("gadgets.giveYourAgentPlaceEveryday")}
      onBack={() => navigate("/gadgets")}
    >
      <VStack
        as="section"
        gap={4}
        padding={5}
        className="gadget-setup-handoff"
        aria-labelledby="gadget-pairing-title"
      >
        <HStack gap={3} vAlign="center">
          <Smartphone strokeWidth={1.4} aria-hidden="true" />
          <h3 id="gadget-pairing-title">{t("gadgets.pairWithYourIphone")}</h3>
        </HStack>
        <HStack gap={5} wrap="wrap" vAlign="center">
          <VStack gap={4} className="gadget-pairing-copy">
            <p>
              {t("gadgets.bluetoothPairingRequiresImpoApp")}
            </p>
            <p className="muted">
              {t("gadgets.thenSignHereWithSame")}
            </p>
            <Button
              label={t("gadgets.getImpoIphone")}
              href="https://apps.apple.com/app/id6816377222"
              target="_blank"
              rel="noopener noreferrer"
              variant="primary"
              endContent={<ArrowUpRight />}
            />
          </VStack>
          <VStack gap={2} className="gadget-pairing-qr" hAlign="center">
            <img
              src="/app/assets/download-ios-app-store.svg"
              alt={t("gadgets.scanGetImpoIphoneApp")}
              width="200"
              height="200"
            />
            <small>{t("gadgets.scanWithYourIphone")}</small>
          </VStack>
        </HStack>
      </VStack>
      <GadgetDiscovery />
      <Button
        label={t("gadgets.backGadgets")}
        variant="ghost"
        onClick={() => navigate("/gadgets")}
      />
    </Page>
  );
}

function GadgetTabs({
  device,
  onChange,
}: {
  device: boolean;
  onChange: (device: boolean) => void;
}) {
  return (
    <HStack
      role="tablist"
      aria-label={t("gadgets.gadgetView")}
      gap={2}
      wrap="wrap"
      className="gadget-tabs"
    >
      <Button
        label={t("gadgets.task")}
        role="tab"
        aria-selected={!device}
        aria-controls="gadget-conversation"
        variant={device ? "secondary" : "primary"}
        onClick={() => onChange(false)}
      />
      <Button
        label={t("gadgets.device")}
        role="tab"
        aria-selected={device}
        aria-controls="gadget-device"
        variant={device ? "primary" : "secondary"}
        onClick={() => onChange(true)}
      />
    </HStack>
  );
}

function GadgetDetail({
  gadget,
  stale,
  refresh,
}: {
  gadget: Gadget;
  stale: boolean;
  refresh: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const location = useLocation();
  const backTo = gadgetBackTarget(location.state);
  const changeView = (params: Record<string, string>) =>
    setParams(params, { state: location.state });
  const view = params.get("view");
  const [opening, setOpening] = useState(false);
  const [error, setError] = useState<unknown>();
  const [management, setManagement] = useState<"share" | "move" | "leave">();
  const [notice, setNotice] = useState<string>();
  const taskId = gadget.conversation?.taskId;
  const show = (device: boolean) =>
    changeView(device ? { view: "device" } : {});
  const editFromHere = (target: "edit" | "remove") =>
    changeView(view === "device" ? { view: target } : { view: target, from: "task" });
  const closeEdit = () => show(params.get("from") !== "task");
  // Only the owner renames, unpairs or shares a gadget; a member can leave (contracts/gadget-sharing.md).
  const share = gadget.share;
  const member = share?.role === "member" ? share : undefined;
  const inFamily = useInFamily();
  const canShare = !member && !inFamily;
  const familyEnabled = useFamilyEnabled();
  const family = useFamily(canShare && familyEnabled).data?.family;
  const contexts = useContexts(canShare && familyEnabled).data?.contexts;
  const keptContexts = useAccountUnread()?.groupContexts;
  const groups = canShare && familyEnabled ? switchFamilies(contexts ?? keptContexts, family, undefined, undefined) : [];
  const moveTo = groups.length ? groups : undefined;
  const { locked } = useOpenGroupWork();
  const liveAction = gadget.online && !stale && !locked && <Button
    label={gadget.live ? t("gadgets.joinLive") : t("gadgets.goLive")}
    icon={<AudioLines />} variant="primary"
    onClick={() => changeView(view === "device" ? { view: "live", from: "device" } : { view: "live" })} />;
  const leave = async () => {
    if (!member) return;
    await api.mutate(
      `/gadgets/pairings/${encodeURIComponent(gadget.pairingId)}/members/${encodeURIComponent(member.membershipId)}`,
      {},
      "DELETE",
    );
    await cache.cancelQueries({ queryKey: ["/gadgets"] });
    cache.setQueryData<{ gadgets: Gadget[] }>(
      ["/gadgets"],
      (page) =>
        page && {
          ...page,
          gadgets: page.gadgets.filter(
            (value) => value.pairingId !== gadget.pairingId,
          ),
        },
    );
    navigate("/gadgets", { replace: true });
    void cache.invalidateQueries({ queryKey: ["/gadgets"] });
  };
  const startShare = () => {
    setNotice(undefined);
    setManagement("share");
  };
  const closeManagement = () => setManagement(undefined);
  const actions = <>
    <MoreMenu label={t("gadgets.options")} variant="toolbar" items={[
      { label: t("gadgets.refreshGadget"), icon: <RefreshCw />, onClick: refresh },
      ...(canShare ? [{ label: t("gadgets.share"), icon: <Users />, onClick: startShare }] : []),
      ...(moveTo ? [{ label: t("family.moveToGroup"), icon: <Waypoints />, onClick: () => setManagement("move") }] : []),
      ...(!member ? [
        { label: t("gadgets.renameGadget"), icon: <Pencil />, onClick: () => editFromHere("edit") },
        { label: t("gadgets.removeGadget"), icon: <Trash2 />, onClick: () => editFromHere("remove") },
      ] : [{ label: t("gadgets.leave"), onClick: () => setManagement("leave") }]),
    ]} />
    <ConversationCallButton target={conversationCallTarget({ taskId, name: gadget.name, gadgetId: gadget.pairingId,
      gadgetView: view === "device" ? "device" : undefined, family: !!api.owner })} />
  </>;
  const managementContent = <>
    {notice && <p className="muted" role="status">{notice}</p>}
    {canShare && management === "share" && <ShareGadgetDialog
      gadget={gadget}
      path={`/gadgets/pairings/${encodeURIComponent(gadget.pairingId)}/members`}
      onClose={closeManagement}
      onSent={() => {
        closeManagement();
        setNotice(t("gadgets.inviteSent"));
        void cache.invalidateQueries({ queryKey: ["gadget-members", gadget.pairingId] });
        void cache.invalidateQueries({ queryKey: ["/gadgets"] });
      }}
    />}
    {moveTo && management === "move" && <MoveToGroup gadget={gadget} groups={moveTo} onClose={closeManagement} />}
    {member && management === "leave" && <ConfirmDialog open onOpenChange={closeManagement}
      label={t("gadgets.leave")} title={leaveTitle(gadget.name)} description={leaveDescription()} action={leave} />}
  </>;
  if (view === "edit" && !member)
    return <RenameGadget gadget={gadget} stale={stale} onDone={closeEdit}
      onRemove={() => changeView(params.get("from") === "task" ? { view: "remove", from: "task" } : { view: "remove" })} />;
  if (view === "live" && locked) return <Navigate to={location.pathname} state={location.state} replace />;
  if (view === "live")
    return (
      <GadgetLive
        key={gadget.pairingId}
        gadget={gadget}
        backToChat={params.get("from") === "chat"}
        onDone={() => params.get("from") === "chat" ? navigate(liveChatReturn(location.state) ?? "/")
          : changeView(params.get("from") === "device" ? { view: "device" } : {})}
      />
    );
  if (view === "remove" && !member)
    return (
      <>
        <TopBar title={t("gadgets.removeGadget")} onBack={closeEdit} />
        <VStack className="page">
          <RemoveGadget gadget={gadget} onCancel={closeEdit} />
        </VStack>
      </>
    );
  if (view === "device")
    return (
      <>
        <TopBar
          title={gadget.name}
          onBack={() => navigate(backTo)}
          trailing={actions}
        />
        <VStack
          id="gadget-device"
          role="tabpanel"
          aria-label={t("gadgets.device")}
          className="page"
        >
          <VStack className="gadget-stage small-stage">
            <GadgetTile large />
          </VStack>
          <PageHeading title={gadget.name} />
          <HStack gap={3} wrap="wrap" vAlign="center">
            <Connection gadget={gadget} stale={stale} />
            {liveAction}
          </HStack>
          {managementContent}
          {gadgetLocationLabel(gadget.location) && <small>{gadgetLocationLabel(gadget.location)}</small>}
          {member && <small>{gadgetShareLabel(gadget)}</small>}
          <GadgetTabs device onChange={show} />
          <VStack gap={2}>
            <p className="muted">
              {t("gadgets.deviceActionsUseThisGadget")}
            </p>
            {!gadgetIsSetUp(gadget) && !member && (
              <small data-testid="gadget-setup-hint">
                {t("gadgets.describeThisGadget")}{" "}
                <a
                  href="https://impo.ai/developers/"
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  {t("gadgets.impoDeveloperPlatform")}
                </a>{" "}
                {t("gadgets.giveAgentItsInstructions")}
              </small>
            )}
          </VStack>
          <Row
            title={t("outgoingMessages.openTask")}
            icon={MessageCircle}
            onClick={() => show(false)}
          />
          <hr className="rule" />
          <VStack gap={3}>
            <Eyebrow>{t("gadgets.device")}</Eyebrow>
            {!member && (
              <Row
                title={t("gadgets.renameGadget")}
                detail={gadget.name}
                icon={Pencil}
                onClick={() => changeView({ view: "edit" })}
              />
            )}
            <VStack gap={1}>
              <small>{t("gadgets.type")} {gadgetOriginLabel(gadget)}</small>
              {gadget.platform && <small>{t("gadgets.platform")} {gadget.platform}</small>}
              {gadget.version && <small>{t("gadgets.version")} {gadget.version}</small>}
            </VStack>
          </VStack>
          {/* A Family gadget is the whole Family's; it is never shared person to person. */}
          {canShare && <GadgetSharing gadget={gadget} onShare={startShare} />}
          {moveTo && <VStack gap={3} as="section" aria-label={t("settings.group")}>
            <Eyebrow>{t("settings.group")}</Eyebrow>
            <Button label={t("family.moveToGroup")} variant="secondary" onClick={() => setManagement("move")} />
          </VStack>}
          {/* Every command the gadget runs, as the server's prototype (contracts/client-protocol.md, Gadgets). */}
          {!!gadget.commands?.length && (
            <VStack gap={3}>
              <Eyebrow>{t("desktop.commands")}</Eyebrow>
              {gadget.commands.map((command) => (
                <VStack gap={1} key={command.name}>
                  <pre className="prototype">{command.prototype}</pre>
                  {command.description && (
                    <p className="muted">{command.description}</p>
                  )}
                </VStack>
              ))}
            </VStack>
          )}
          {!!gadget.events?.length && (
            <VStack gap={3}>
              <Eyebrow>{t("gadgets.eventTriggers")}</Eyebrow>
              {gadget.events.map((event) => (
                <VStack gap={1} key={event.name}>
                  <strong>{humanStatus(event.name)}</strong>
                  <p className="muted">{event.description}</p>
                </VStack>
              ))}
            </VStack>
          )}
          {gadget.instructions && (
            <VStack gap={3}>
              <Eyebrow>{t("gadgets.aboutThisGadget")}</Eyebrow>
              <p className="muted">{gadget.instructions}</p>
            </VStack>
          )}
          {member ? (
            <Button
              label={t("gadgets.leave")}
              variant="destructive"
              onClick={() => setManagement("leave")}
            />
          ) : (
            <Button
              label={t("gadgets.removeGadget")}
              icon={<Trash2 />}
              variant="ghost"
              width="100%"
              onClick={() => changeView({ view: "remove" })}
            />
          )}
        </VStack>
      </>
    );
  return (
    <VStack className="chat-page" gap={0}>
      <TopBar
        title={gadget.name}
        onBack={() => navigate(backTo)}
        trailing={<><HeaderSpeaking />{actions}</>}
      />
      <HStack className="gadget-chat-bar" gap={4} vAlign="center" wrap="wrap">
        <GadgetTabs device={false} onChange={show} />
        {gadgetLocationLabel(gadget.location) && <small>{gadgetLocationLabel(gadget.location)}</small>}
        {!gadget.online || stale ? (
          <span className="status attention grow">
            {stale
              ? t("gadgets.connectionStatusUnavailableDeviceActions")
              : t("gadgets.offlineYouCanKeepTalking")}
          </span>
        ) : (
          <>
            <Connection gadget={gadget} />
            {liveAction}
          </>
        )}
      </HStack>
      {managementContent}
      <VStack
        id="gadget-conversation"
        role="tabpanel"
        aria-label={t("gadgets.task")}
        className="chat-page"
        gap={0}
      >
        {taskId ? (
          <Chat
            key={taskId}
            conversationId={taskId}
            embedded
            gadgetName={gadget.name}
          />
        ) : locked ? <GroupWorkNotice /> : (
          <VStack gap={4} className="page">
            <h2>{t("gadgets.taskThisGadget")}</h2>
            <p className="muted">
              {gadget.nodeId
                ? t("gadgets.startHereOrSpeakYour")
                : t("gadgets.finishConnectingThisGadgetYour")}
            </p>
            {!!gadget.nodeId && (
              <Button
                label={t("outgoingMessages.openTask")}
                variant="primary"
                width="100%"
                isLoading={opening}
                onClick={async () => {
                  setOpening(true);
                  setError(undefined);
                  try {
                    const conversation = await api.mutate<{ taskId: string }>(
                      `/gadgets/pairings/${gadget.pairingId}/conversation`,
                      {},
                    );
                    // A /gadgets poll that started before the call would bring back no conversation.
                    await cache.cancelQueries({ queryKey: ["/gadgets"] });
                    cache.setQueryData<{ gadgets: Gadget[] }>(
                      ["/gadgets"],
                      (page) =>
                        page && {
                          gadgets: page.gadgets.map((value) =>
                            value.pairingId === gadget.pairingId
                              ? { ...value, conversation }
                              : value,
                          ),
                        },
                    );
                  } catch (error) {
                    setError(error);
                  } finally {
                    setOpening(false);
                  }
                }}
              />
            )}
            {!!error && <ErrorNotice error={error} />}
          </VStack>
        )}
      </VStack>
    </VStack>
  );
}

/**
 * Move to Family (contracts/family.md, Gadgets): the owner of a Personal gadget gives it to their
 * Family without pairing it again. Shown only behind the Family gate and once there is a Family.
 */
function MoveToGroup({ gadget, groups, onClose }: {
  gadget: Gadget;
  groups: { id: string; name: string }[];
  onClose: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const navigate = useNavigate();
  const [moving, setMoving] = useState<string>();
  const [error, setError] = useState<string>();
  const move = async (group: { id: string; name: string }) => {
    setMoving(group.id);
    setError(undefined);
    try {
      await api.mutate(
        `/gadgets/pairings/${encodeURIComponent(gadget.pairingId)}/move`,
        { ownerId: group.id },
      );
    } catch (cause) {
      setError(moveGadgetError(cause));
      setMoving(undefined);
      return;
    }
    await cache.cancelQueries({ queryKey: ["/gadgets"] });
    cache.setQueryData<{ gadgets: Gadget[] }>(
      ["/gadgets"],
      (page) =>
        page && {
          ...page,
          gadgets: page.gadgets.filter(
            (value) => value.pairingId !== gadget.pairingId,
          ),
        },
    );
    const moved: MovedGadget = {
      gadget: gadget.name,
      familyId: group.id,
      familyName: group.name,
    };
    navigate("/gadgets", { replace: true, state: { moved } });
    void cache.invalidateQueries({ queryKey: ["/gadgets"] });
  };
  return (
    <Dialog isOpen purpose="form" width={420} onOpenChange={(open) => { if (!open && !moving) onClose(); }}>
      <DialogHeader title={t("family.moveGadgetToGroup", { name: gadget.name })} onOpenChange={() => { if (!moving) onClose(); }} />
      <DialogBody>
        <VStack gap={3}>
          <GroupRulesList kind="move" />
          {groups.map((group) => (
            <Button key={group.id} label={group.name} variant="secondary" width="100%" className="fills-width"
              isLoading={moving === group.id} isDisabled={!!moving} onClick={() => void move(group)} />
          ))}
          {error && <ErrorNotice error={error} />}
        </VStack>
      </DialogBody>
    </Dialog>
  );
}

type MovedGadget = { gadget: string; familyId: string; familyName: string };
/** After Move to Family: where the gadget went, and the offer to switch there. */
function MovedNotice() {
  const location = useLocation();
  const navigate = useNavigate();
  const { switchTo } = useActiveOwner();
  const moved = (location.state as { moved?: MovedGadget } | null)?.moved;
  if (!moved) return null;
  const dismiss = () =>
    navigate(location.pathname + location.search, {
      replace: true,
      state: null,
    });
  return (
    <Banner
      status="success"
      title={t("gadgets.gadgetNowFamilyname", { gadget: moved.gadget, familyName: moved.familyName })}
      description={t("gadgets.everyoneGroupCanUseManage")}
      collapsible={false}
      isDismissable
      onDismiss={dismiss}
      endContent={
        <Button
          label={t("gadgets.switchFamilyname", { familyName: moved.familyName })}
          variant="primary"
          onClick={() => switchTo(moved.familyId)}
        />
      }
      data-testid="gadget-moved"
    />
  );
}

/** The owner's people for a gadget: who uses it, who is invited, and Share… (contracts/gadget-sharing.md). */
function GadgetSharing({ gadget, onShare }: { gadget: Gadget; onShare: () => void }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const query = useGadgetMembers(gadget.pairingId);
  const members = query.data?.members ?? [];
  const path = `/gadgets/pairings/${encodeURIComponent(gadget.pairingId)}/members`;
  // The list's "Shared with" line counts the same members.
  const refresh = () =>
    Promise.all([
      cache.invalidateQueries({
        queryKey: ["gadget-members", gadget.pairingId],
      }),
      cache.invalidateQueries({ queryKey: ["/gadgets"] }),
    ]);
  return (
    <VStack gap={3} as="section" aria-label={t("gadgets.sharing")}>
      <Eyebrow>{t("gadgets.sharing")}</Eyebrow>
      {query.isPending ? (
        <small className="muted" role="status">
          {t("settings.loading")}
        </small>
      ) : query.error ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : (
        !!members.length && (
          <ul className="gadget-list">
            {members.map((member) => (
              <li key={member.id}>
                <HStack
                  gap={3}
                  vAlign="center"
                  data-member-status={member.status}
                >
                  <p className="row-title grow">{memberTitle(member)}</p>
                  <Confirm
                    label={memberAction(member)}
                    title={removeMemberTitle(member)}
                    description={removeMemberDescription(gadget.name)}
                    action={async () => {
                      await api.mutate(
                        `${path}/${encodeURIComponent(member.id)}`,
                        {},
                        "DELETE",
                      );
                      await refresh();
                    }}
                  />
                </HStack>
              </li>
            ))}
          </ul>
        )
      )}
      <Button
        label={t("gadgets.share")}
        icon={<Users />}
        variant="secondary"
        width="100%"
        onClick={onShare}
      />
    </VStack>
  );
}

/** One field: an email address, or a phone number with its country code. */
function ShareGadgetDialog({
  gadget,
  path,
  onClose,
  onSent,
}: {
  gadget: Gadget;
  path: string;
  onClose: () => void;
  onSent: () => void;
}) {
  const { api } = useSession();
  const [contact, setContact] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const body = inviteBody(contact);
  const close = (open: boolean) => {
    if (!open && !busy) onClose();
  };
  const send = async () => {
    if (busy || !body) return;
    setBusy(true);
    setError(undefined);
    try {
      await api.mutate(path, body);
      onSent();
    } catch (cause) {
      setError(inviteErrorMessage(cause));
      setBusy(false);
    }
  };
  return (
    <Dialog isOpen purpose="form" width={420} onOpenChange={close}>
      <DialogHeader title={shareTitle(gadget.name)} onOpenChange={close} />
      <DialogBody>
        <TextInput
          label={t("gadgets.emailOrPhoneNumber")}
          isLabelHidden
          placeholder={t("gadgets.emailOrPhoneNumber")}
          value={contact}
          onChange={(value) => {
            setContact(value);
            setError(undefined);
          }}
          onEnter={() => void send()}
          isDisabled={busy}
          hasAutoFocus
          autoComplete="off"
          description={shareHelp(gadget.name)}
          status={error ? { type: "error", message: error } : undefined}
        />
        <HStack hAlign="end" gap={2}>
          <Button
            label={t("gadgets.sendInvite")}
            variant="primary"
            isLoading={busy}
            isDisabled={!body}
            onClick={() => void send()}
          />
        </HStack>
      </DialogBody>
    </Dialog>
  );
}

function RemoveGadget({
  gadget,
  onCancel,
}: {
  gadget: Gadget;
  onCancel: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const removeGadget = async () => {
    await api.mutate(`/gadgets/pairings/${gadget.pairingId}`, {}, "DELETE");
    await cache.cancelQueries({ queryKey: ["/gadgets"] });
    cache.setQueryData<{ gadgets: Gadget[] }>(
      ["/gadgets"],
      (page) =>
        page && {
          gadgets: page.gadgets.filter(
            (value) => value.pairingId !== gadget.pairingId,
          ),
        },
    );
    navigate("/gadgets", { replace: true });
    void cache.invalidateQueries({ queryKey: ["/gadgets"] });
  };
  const remove = async () => {
    setBusy(true);
    setError(undefined);
    try {
      await removeGadget();
    } catch (error) {
      setError(error);
      setBusy(false);
    }
  };
  useNativeConfirm(macDesktop, {
    title: `${t("familySettings.remove")} ${gadget.name}?`,
    detail: t("gadgets.thisDisconnectsGadgetFromYour"),
    confirm: t("gadgets.removeGadget"),
  }, removeGadget, onCancel);
  if (macDesktop) return null;
  return (
    <VStack
      gap={5}
      className="gadget-confirmation"
      role="group"
      aria-labelledby="gadget-remove-title"
    >
      <Trash2
        className="gadget-confirmation-icon"
        strokeWidth={1.5}
        aria-hidden="true"
      />
      <h2 id="gadget-remove-title">{t("familySettings.remove")} {gadget.name}?</h2>
      <p className="muted">
        {t("gadgets.thisDisconnectsGadgetFromYour")}
      </p>
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2}>
        <Button
          label={t("gadgets.removeGadget")}
          variant="destructive"
          width="100%"
          isLoading={busy}
          onClick={() => void remove()}
        />
        <Button
          label={t("settings.cancel")}
          variant="ghost"
          width="100%"
          isDisabled={busy}
          onClick={onCancel}
        />
      </VStack>
    </VStack>
  );
}

function RenameGadget({
  gadget,
  stale,
  onDone,
  onRemove,
}: {
  gadget: Gadget;
  stale: boolean;
  onDone: () => void;
  onRemove: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [name, setName] = useState(gadget.name);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [removing, setRemoving] = useState(false);
  const trimmedName = name.trim();
  const invalidName =
    !trimmedName ||
    [...trimmedName].length > 80 ||
    /[\u0000-\u001f\u007f-\u009f]/u.test(trimmedName);
  const save = async () => {
    if (busy || invalidName || trimmedName === gadget.name) return;
    setBusy(true);
    setError(undefined);
    try {
      const renamed = await api.mutate<{ name: string }>(
        `/gadgets/pairings/${gadget.pairingId}`,
        { name: trimmedName },
        "PATCH",
      );
      await cache.cancelQueries({ queryKey: ["/gadgets"] });
      cache.setQueryData<{ gadgets: Gadget[] }>(
        ["/gadgets"],
        (page) =>
          page && {
            gadgets: page.gadgets.map((value) =>
              value.pairingId === gadget.pairingId
                ? { ...value, name: renamed.name }
                : value,
            ),
          },
      );
      onDone();
      void cache.invalidateQueries({ queryKey: ["/gadgets"] });
    } catch (error) {
      setError(error);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Page
      topTitle={t("gadgets.renameGadget")}
      eyebrow={t("gadgets.renameGadget")}
      title={gadget.name}
      onBack={onDone}
    >
      <HStack gap={4} vAlign="center">
        <GadgetTile />
        <Connection gadget={gadget} stale={stale} />
      </HStack>
      <TextInput
        label={t("gadgets.gadgetName")}
        value={name}
        onChange={setName}
        onEnter={() => void save()}
        isDisabled={busy}
        hasAutoFocus
        description={t("gadgets.useNameYouCanRecognize")}
        status={
          invalidName
            ? {
                type: "error",
                message:
                  t("gadgets.enterNameBetween180"),
              }
            : undefined
        }
      />
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2}>
        <Button
          label={t("gadgets.saveName")}
          variant="primary"
          width="100%"
          isLoading={busy}
          isDisabled={invalidName || trimmedName === gadget.name}
          onClick={() => void save()}
        />
        <Button
          label={t("settings.cancel")}
          variant="ghost"
          width="100%"
          isDisabled={busy}
          onClick={onDone}
        />
      </VStack>
      <hr className="rule" />
      <Row
        title={t("gadgets.removeGadget")}
        icon={Trash2}
        onClick={macDesktop ? () => setRemoving(true) : onRemove}
      />
      {removing && <RemoveGadget gadget={gadget} onCancel={() => setRemoving(false)} />}
    </Page>
  );
}
