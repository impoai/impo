import { useState } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import {
  ArrowUpRight,
  MessageCircle,
  Pencil,
  Plus,
  RefreshCw,
  Settings2,
  Smartphone,
  Trash2,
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
  humanStatus,
} from "./ui";
import { useGadgets, useSession } from "./session";
import { gadgetIsSetUp, gadgetOriginLabel, type Gadget } from "./api/types";
import Chat from "./Chat";

/** Fictional hardware concepts from site/assets/gadgets; never shown as a user's own device. */
const concepts = "/app/assets/gadgets";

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

function Concepts() {
  return (
    <>
      <hr className="rule" />
      <VStack gap={4}>
        <Eyebrow>A family taking shape</Eyebrow>
        <HStack gap={3} className="gadget-concepts">
          {["Pendant", "Speaker", "Camera"].map((name) => (
            <VStack gap={2} key={name}>
              <img
                src={`${concepts}/${name.toLowerCase()}.webp`}
                alt={`${name} concept`}
              />
              <small>{name}</small>
            </VStack>
          ))}
        </HStack>
        <small>Hardware concepts · Availability will be announced.</small>
      </VStack>
    </>
  );
}

export default function Gadgets() {
  const query = useGadgets();
  const { pairingId } = useParams();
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
  const setUp = () => navigate("/gadgets?view=setup");
  return (
    <Page
      topTitle="Gadgets"
      eyebrow="Gadgets"
      title="A space for each gadget."
      description="Keep its conversation, connection and capabilities together."
    >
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
            label="Back to Gadgets"
            onClick={() => navigate("/gadgets")}
          />
        </Empty>
      ) : !featured ? (
        <VStack gap={5}>
          <VStack className="gadget-stage">
            <img
              src={`${concepts}/robot.webp`}
              alt="Concept of an Impo desk robot"
            />
          </VStack>
          <h2>A proactive agent, always around you.</h2>
          <p className="muted">
            Impo gadgets are small companions that listen, see and speak for
            your agent at home and on the go. They are on their way; the first
            ones are planned for the end of the year.
          </p>
          <Button
            label="Set up a gadget"
            icon={<Plus />}
            variant="primary"
            width="100%"
            onClick={setUp}
          />
        </VStack>
      ) : (
        <VStack gap={4}>
          <ul className="gadget-list">
            <li className="surface gadget-card">
              <HStack gap={4} vAlign="center">
                <GadgetTile />
                <VStack gap={2} className="grow">
                  <Connection gadget={featured} />
                  <h2>{featured.name}</h2>
                  <small>{gadgetOriginLabel(featured)}</small>
                </VStack>
              </HStack>
              <Button
                label="Open gadget"
                icon={<ArrowUpRight />}
                variant="primary"
                width="100%"
                onClick={() => navigate(`/gadgets/${featured.pairingId}`)}
              />
            </li>
            {gadgets
              .filter((value) => value !== featured)
              .map((value) => (
                <li key={value.pairingId}>
                  <Row
                    icon={Waypoints}
                    title={value.name}
                    detail={`${connectionLabel(value)} · ${gadgetOriginLabel(value)}`}
                    onClick={() => navigate(`/gadgets/${value.pairingId}`)}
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
      {!query.isPending && !query.error && !pairingId && <Concepts />}
    </Page>
  );
}

/** Web and Desktop have no Bluetooth setup: they hand off to the iPhone app. */
function GadgetSetup() {
  const navigate = useNavigate();
  return (
    <Page
      topTitle="Set up a gadget"
      eyebrow="Gadget setup"
      title="Start with your iPhone."
      onBack={() => navigate("/gadgets")}
    >
      <Smartphone
        className="gadget-handoff-icon"
        strokeWidth={1.4}
        aria-hidden="true"
      />
      <VStack gap={4}>
        <p>
          Pair your gadget in the Impo app for iPhone. Bluetooth setup is not
          available here yet.
        </p>
        <p className="muted">
          Once it is paired, sign in to the same account here to see your gadget
          and continue its conversation.
        </p>
      </VStack>
      <Button
        label="Back to Gadgets"
        variant="primary"
        width="100%"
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
  const view = params.get("view");
  const [opening, setOpening] = useState(false);
  const [error, setError] = useState<unknown>();
  const taskId = gadget.conversation?.taskId;
  const capabilities = Object.entries(gadget.capabilities || {}).filter(
    ([, value]) => value != null && value !== false,
  );
  const show = (device: boolean) => setParams(device ? { view: "device" } : {});
  const toDevice = () => setParams({ view: "device" });
  if (view === "edit")
    return <RenameGadget gadget={gadget} stale={stale} onDone={toDevice} />;
  if (view === "remove")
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
          onBack={() => navigate("/gadgets")}
          trailing={<DetailActions refresh={refresh} />}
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
          <GadgetTabs device onChange={show} />
          <VStack gap={2}>
            <p className="muted">
              Device actions use this gadget's connection and capabilities.
            </p>
            {!gadgetIsSetUp(gadget) && (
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
            <Row
              title="Rename gadget"
              detail={gadget.name}
              icon={Pencil}
              onClick={() => setParams({ view: "edit" })}
            />
            <VStack gap={1}>
              <small>Type · {gadgetOriginLabel(gadget)}</small>
              {gadget.platform && <small>Platform · {gadget.platform}</small>}
              {gadget.version && <small>Version · {gadget.version}</small>}
              {!!capabilities.length && (
                <small>
                  Capabilities ·{" "}
                  {capabilities.map(([name]) => humanStatus(name)).join(", ")}
                </small>
              )}
            </VStack>
          </VStack>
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
          <Button
            label="Remove gadget"
            icon={<Trash2 />}
            variant="ghost"
            width="100%"
            onClick={() => setParams({ view: "remove" })}
          />
        </VStack>
      </>
    );
  return (
    <VStack className="chat-page" gap={0}>
      <TopBar
        title={gadget.name}
        onBack={() => navigate("/gadgets")}
        trailing={<DetailActions refresh={refresh} />}
      />
      <HStack className="gadget-chat-bar" gap={4} vAlign="center" wrap="wrap">
        <GadgetTabs device={false} onChange={show} />
        {!gadget.online || stale ? (
          <span className="status attention grow">
            {stale
              ? "Connection status is unavailable. Device actions may fail."
              : "Offline · You can keep talking here. Device actions need this gadget online."}
          </span>
        ) : (
          <Connection gadget={gadget} />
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
          <Chat key={taskId} conversationId={taskId} embedded />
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
        onClick={() => setParams({ view: "remove" })}
      />
    </Page>
  );
}
