import { gadgetLocationLabel } from "./gadget-location";

import { ConversationCallButton } from "./ConversationCallButton";
import { conversationCallTarget } from "./conversation-call";
import { gadgetBackTarget, gadgetPage } from "./gadget-navigation";
import {
  useActiveOwner,
  useFamily,
  useFamilyEnabled,
  useInFamily,
  useSpaceLine,
} from "./FamilyContext";
import {
  moveGadgetDescription,
  moveGadgetError,
  moveGadgetLabel,
  moveGadgetTitle,
} from "./family";
import { useState } from "react";
import {
  useLocation,
  useNavigate,
  useParams,
  useSearchParams,
} from "react-router";
import { Banner } from "@astryxdesign/core/Banner";
import { useQueryClient } from "@tanstack/react-query";
import {
  ArrowUpRight,
  MessageCircle,
  Pencil,
  Plus,
  AudioLines,
  RefreshCw,
  Settings2,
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
import { TaskUnreadMark } from "./read-state";
import { GadgetDiscovery } from "./GadgetDiscovery";

function connectionLabel(gadget: Gadget, stale = false) {
  return stale
    ? "Connection unknown"
    : !gadget.nodeId
      ? "Setup incomplete"
      : gadget.online
        ? "Connected"
        : "Offline";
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
        stale={!!query.error}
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
      topTitle="Gadgets"
      onBack={pairingId ? () => navigate(backTo) : undefined}
      space={space}
      eyebrow="Gadgets"
      title="A space for each gadget."
      description="Keep its conversation, connection and capabilities together."
    >
      {/* Gadget sharing lives in Personal (contracts/family.md, Gadgets). */}
      {!pairingId && <MovedNotice />}
      {!pairingId && !inFamily && <GadgetInvites />}
      {query.isPending ? (
        <Loading label="Loading gadgets…" />
      ) : query.error ? (
        <VStack gap={4} className="surface gadget-card" role="alert">
          <span className="status attention">
            {query.error instanceof Error
              ? query.error.message
              : String(query.error)}
          </span>
          <Button
            label="Try again"
            variant="primary"
            width="100%"
            onClick={() => void query.refetch()}
          />
        </VStack>
      ) : pairingId ? (
        <Empty
          title="Gadget not found"
          body="This gadget is no longer connected to your account."
        >
          <Button
            label={backTo === "/location" ? "Back to Home" : "Back to Gadgets"}
            onClick={() => navigate(backTo)}
          />
        </Empty>
      ) : !featured ? (
        <VStack gap={5}>
          <h2>agent around you</h2>
          <p className="muted">
            A gadget is a small device that listens, sees or speaks for your
            agent. Build one with the Impo Gadget SDK on an ESP32 board, or set
            up a gadget you already have. Each gadget gets its own conversation
            here, and you can talk to it live.
          </p>
          <Button
            label="Set up a gadget"
            icon={<Plus />}
            variant="primary"
            width="100%"
            onClick={setUp}
          />
          <Button
            label="Build a gadget with the SDK"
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
                  <Connection gadget={featured} />
                  <h2>{featured.name}<TaskUnreadMark taskId={featured.conversation?.taskId} /></h2>
                  {gadgetLocationLabel(featured.location) && <small>{gadgetLocationLabel(featured.location)}</small>}
                  <small>{gadgetOriginLabel(featured)}</small>
                  {featuredShare && <small>{featuredShare}</small>}
                </VStack>
              </HStack>
              <Button
                label="Open gadget"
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
                    title={<>{value.name}<TaskUnreadMark taskId={value.conversation?.taskId} /></>}
                    detail={<>{[connectionLabel(value), gadgetOriginLabel(value), gadgetShareLabel(value)].filter(Boolean).join(" · ")}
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
            label="Set up a gadget"
            icon={<Plus />}
            variant="ghost"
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
    <VStack gap={3} as="section" aria-label="Invites">
      <Eyebrow>Invites</Eyebrow>
      <ul className="gadget-list">
        {invites.map((invite) => (
          <li key={invite.id} className="surface gadget-card">
            <HStack gap={4} vAlign="center">
              <GadgetTile />
              <p className="grow">{inviteLine(invite)}</p>
            </HStack>
            <HStack gap={2} wrap="wrap">
              <Button
                label="Accept"
                variant="primary"
                isLoading={answering?.id === invite.id && answering.accept}
                isDisabled={!!answering}
                onClick={() => void respond(invite, true)}
              />
              <Button
                label="Decline"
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
      topTitle="Set up a gadget"
      eyebrow="Gadget setup"
      title="agent around you"
      description="Give your agent a place in everyday life."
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
          <h3 id="gadget-pairing-title">Pair with your iPhone.</h3>
        </HStack>
        <HStack gap={5} wrap="wrap" vAlign="center">
          <VStack gap={4} className="gadget-pairing-copy">
            <p>
              Bluetooth pairing requires the Impo app for iPhone. Web, Desktop
              and Android do not support pairing yet.
            </p>
            <p className="muted">
              Then sign in here with the same account to see its connection,
              open its conversation and go Live.
            </p>
            <Button
              label="Get Impo for iPhone"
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
              alt="Scan to get Impo for iPhone on the App Store"
              width="200"
              height="200"
            />
            <small>Scan with your iPhone</small>
          </VStack>
        </HStack>
      </VStack>
      <GadgetDiscovery />
      <Button
        label="Back to Gadgets"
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
      aria-label="Gadget view"
      gap={2}
      className="gadget-tabs"
    >
      <Button
        label="Conversation"
        role="tab"
        aria-selected={!device}
        aria-controls="gadget-conversation"
        variant={device ? "secondary" : "primary"}
        onClick={() => onChange(false)}
      />
      <Button
        label="Device"
        role="tab"
        aria-selected={device}
        aria-controls="gadget-device"
        variant={device ? "primary" : "secondary"}
        onClick={() => onChange(true)}
      />
    </HStack>
  );
}

/** Mirrors the iOS gadget options: refresh sits beside Settings in the detail header. */
function DetailActions({ refresh }: { refresh: () => void }) {
  const navigate = useNavigate();
  return (
    <>
      <Button
        label="Refresh gadget"
        icon={<RefreshCw />}
        isIconOnly
        variant="ghost"
        onClick={refresh}
      />
      <Button
        label="Settings"
        icon={<Settings2 />}
        isIconOnly
        variant="ghost"
        onClick={() => navigate("/settings")}
      />
    </>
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
  const taskId = gadget.conversation?.taskId;
  const show = (device: boolean) =>
    changeView(device ? { view: "device" } : {});
  const toDevice = () => changeView({ view: "device" });
  // Only the owner renames, unpairs or shares a gadget; a member can leave (contracts/gadget-sharing.md).
  const share = gadget.share;
  const member = share?.role === "member" ? share : undefined;
  const inFamily = useInFamily();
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
  if (view === "edit" && !member)
    return <RenameGadget gadget={gadget} stale={stale} onDone={toDevice} />;
  if (view === "live")
    return (
      <GadgetLive
        key={gadget.pairingId}
        gadget={gadget}
        onDone={() => changeView({})}
      />
    );
  if (view === "remove" && !member)
    return (
      <>
        <TopBar title="Remove gadget" onBack={toDevice} />
        <VStack className="page">
          <RemoveGadget gadget={gadget} onCancel={toDevice} />
        </VStack>
      </>
    );
  if (view === "device")
    return (
      <>
        <TopBar
          title={gadget.name}
          onBack={() => navigate(backTo)}
          trailing={<>
            <DetailActions refresh={refresh} />
            <ConversationCallButton target={conversationCallTarget({ taskId: gadget.conversation?.taskId, name: gadget.name, gadgetId: gadget.pairingId, gadgetView: view === "device" ? "device" : undefined, family: !!api.owner })} />
          </>}
        />
        <VStack
          id="gadget-device"
          role="tabpanel"
          aria-label="Device"
          className="page"
        >
          <VStack className="gadget-stage small-stage">
            <GadgetTile large />
          </VStack>
          <PageHeading title={gadget.name} />
          <Connection gadget={gadget} stale={stale} />
          {gadgetLocationLabel(gadget.location) && <small>{gadgetLocationLabel(gadget.location)}</small>}
          {member && <small>{gadgetShareLabel(gadget)}</small>}
          <GadgetTabs device onChange={show} />
          <VStack gap={2}>
            <p className="muted">
              Device actions use this gadget's connection and capabilities.
            </p>
            {!gadgetIsSetUp(gadget) && !member && (
              <small data-testid="gadget-setup-hint">
                Describe this gadget on the{" "}
                <a
                  href="https://impo.ai/developers/"
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  Impo developer platform
                </a>{" "}
                to give the agent its instructions.
              </small>
            )}
          </VStack>
          <Row
            title="Open conversation"
            icon={MessageCircle}
            onClick={() => show(false)}
          />
          <hr className="rule" />
          <VStack gap={3}>
            <Eyebrow>Device</Eyebrow>
            {!member && (
              <Row
                title="Rename gadget"
                detail={gadget.name}
                icon={Pencil}
                onClick={() => changeView({ view: "edit" })}
              />
            )}
            <VStack gap={1}>
              <small>Type · {gadgetOriginLabel(gadget)}</small>
              {gadget.platform && <small>Platform · {gadget.platform}</small>}
              {gadget.version && <small>Version · {gadget.version}</small>}
            </VStack>
          </VStack>
          {/* A Family gadget is the whole Family's; it is never shared person to person. */}
          {!member && !inFamily && <GadgetSharing gadget={gadget} />}
          {!member && !inFamily && <MoveToFamily gadget={gadget} />}
          {/* Every command the gadget runs, as the server's prototype (contracts/client-protocol.md, Gadgets). */}
          {!!gadget.commands?.length && (
            <VStack gap={3}>
              <Eyebrow>Commands</Eyebrow>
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
              <Eyebrow>Event triggers</Eyebrow>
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
              <Eyebrow>About this gadget</Eyebrow>
              <p className="muted">{gadget.instructions}</p>
            </VStack>
          )}
          {member ? (
            <Confirm
              label="Leave"
              triggerVariant="destructive"
              title={leaveTitle(gadget.name)}
              description={leaveDescription}
              action={leave}
            />
          ) : (
            <Button
              label="Remove gadget"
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
        trailing={<>
            <DetailActions refresh={refresh} />
            <ConversationCallButton target={conversationCallTarget({ taskId: gadget.conversation?.taskId, name: gadget.name, gadgetId: gadget.pairingId, gadgetView: view === "device" ? "device" : undefined, family: !!api.owner })} />
          </>}
      />
      <HStack className="gadget-chat-bar" gap={4} vAlign="center" wrap="wrap">
        <GadgetTabs device={false} onChange={show} />
        {gadgetLocationLabel(gadget.location) && <small>{gadgetLocationLabel(gadget.location)}</small>}
        {!gadget.online || stale ? (
          <span className="status attention grow">
            {stale
              ? "Connection status is unavailable. Device actions may fail."
              : "Offline · You can keep talking here. Device actions need this gadget online."}
          </span>
        ) : (
          <>
            <Connection gadget={gadget} />
            <Button
              label={gadget.live ? "Join Live" : "Go Live"}
              icon={<AudioLines />}
              variant="primary"
              onClick={() => changeView({ view: "live" })}
            />
          </>
        )}
      </HStack>
      <VStack
        id="gadget-conversation"
        role="tabpanel"
        aria-label="Conversation"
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
        ) : (
          <VStack gap={4} className="page">
            <h2>A conversation for this gadget</h2>
            <p className="muted">
              {gadget.nodeId
                ? "Start here or speak to your gadget. Its messages and events share this conversation."
                : "Finish connecting this gadget on your iPhone to start its conversation."}
            </p>
            {!!gadget.nodeId && (
              <Button
                label="Open conversation"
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
function MoveToFamily({ gadget }: { gadget: Gadget }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const navigate = useNavigate();
  const enabled = useFamilyEnabled();
  const family = useFamily(enabled).data?.family;
  if (!enabled || !family) return null;
  return (
    <VStack gap={3} as="section" aria-label="Group">
      <Eyebrow>Group</Eyebrow>
      <Confirm
        label={moveGadgetLabel(family)}
        triggerVariant="secondary"
        title={moveGadgetTitle(gadget, family)}
        description={moveGadgetDescription(gadget, family)}
        action={async () => {
          try {
            await api.mutate(
              `/gadgets/pairings/${encodeURIComponent(gadget.pairingId)}/move`,
              { ownerId: family.id },
            );
          } catch (cause) {
            throw new Error(moveGadgetError(cause));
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
          // The gadget has left Personal, so the list says where it went.
          const moved: MovedGadget = {
            gadget: gadget.name,
            familyId: family.id,
            familyName: family.name,
          };
          navigate("/gadgets", { replace: true, state: { moved } });
          void cache.invalidateQueries({ queryKey: ["/gadgets"] });
        }}
      />
    </VStack>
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
      title={`${moved.gadget} is now in ${moved.familyName}.`}
      description="Everyone in the group can use and manage it."
      collapsible={false}
      isDismissable
      onDismiss={dismiss}
      endContent={
        <Button
          label={`Switch to ${moved.familyName}`}
          variant="primary"
          onClick={() => switchTo(moved.familyId)}
        />
      }
      data-testid="gadget-moved"
    />
  );
}

/** The owner's people for a gadget: who uses it, who is invited, and Share… (contracts/gadget-sharing.md). */
function GadgetSharing({ gadget }: { gadget: Gadget }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const query = useGadgetMembers(gadget.pairingId);
  const [sharing, setSharing] = useState(false);
  const [notice, setNotice] = useState<string>();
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
    <VStack gap={3} as="section" aria-label="Sharing">
      <Eyebrow>Sharing</Eyebrow>
      {query.isPending ? (
        <small className="muted" role="status">
          Loading…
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
                      setNotice(undefined);
                      await refresh();
                    }}
                  />
                </HStack>
              </li>
            ))}
          </ul>
        )
      )}
      {notice && (
        <p className="muted" role="status">
          {notice}
        </p>
      )}
      <Button
        label="Share…"
        icon={<Users />}
        variant="secondary"
        width="100%"
        onClick={() => {
          setNotice(undefined);
          setSharing(true);
        }}
      />
      {sharing && (
        <ShareGadgetDialog
          gadget={gadget}
          path={path}
          onClose={() => setSharing(false)}
          onSent={() => {
            setSharing(false);
            setNotice("Invite sent.");
            void refresh();
          }}
        />
      )}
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
          label="Email or phone number"
          isLabelHidden
          placeholder="Email or phone number"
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
            label="Send invite"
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
  const remove = async () => {
    setBusy(true);
    setError(undefined);
    try {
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
    } catch (error) {
      setError(error);
      setBusy(false);
    }
  };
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
      <h2 id="gadget-remove-title">Remove {gadget.name}?</h2>
      <p className="muted">
        This disconnects the gadget from your account. Its conversation is kept
        in Conversations. Set it up again to reconnect.
      </p>
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2}>
        <Button
          label="Remove gadget"
          variant="destructive"
          width="100%"
          isLoading={busy}
          onClick={() => void remove()}
        />
        <Button
          label="Cancel"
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
}: {
  gadget: Gadget;
  stale: boolean;
  onDone: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [, setParams] = useSearchParams();
  const location = useLocation();
  const [name, setName] = useState(gadget.name);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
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
      topTitle="Rename gadget"
      eyebrow="Rename gadget"
      title={gadget.name}
      onBack={onDone}
    >
      <HStack gap={4} vAlign="center">
        <GadgetTile />
        <Connection gadget={gadget} stale={stale} />
      </HStack>
      <TextInput
        label="Gadget name"
        value={name}
        onChange={setName}
        onEnter={() => void save()}
        isDisabled={busy}
        hasAutoFocus
        description="Use a name you can recognize across your devices."
        status={
          invalidName
            ? {
                type: "error",
                message:
                  "Enter a name between 1 and 80 characters on one line.",
              }
            : undefined
        }
      />
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2}>
        <Button
          label="Save name"
          variant="primary"
          width="100%"
          isLoading={busy}
          isDisabled={invalidName || trimmedName === gadget.name}
          onClick={() => void save()}
        />
        <Button
          label="Cancel"
          variant="ghost"
          width="100%"
          isDisabled={busy}
          onClick={onDone}
        />
      </VStack>
      <hr className="rule" />
      <Row
        title="Remove gadget"
        icon={Trash2}
        onClick={() => setParams({ view: "remove" }, { state: location.state })}
      />
    </Page>
  );
}
