import { useMemo, useState, type CSSProperties } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router";
import { VStack, HStack, StackItem } from "@astryxdesign/core/Stack";
import { Text, Heading } from "@astryxdesign/core/Text";
import { Button } from "@astryxdesign/core/Button";
import { TextInput } from "@astryxdesign/core/TextInput";
import { TextArea } from "@astryxdesign/core/TextArea";
import { Selector } from "@astryxdesign/core/Selector";
import { Card } from "@astryxdesign/core/Card";
import { Code } from "@astryxdesign/core/Code";
import { CodeBlock } from "@astryxdesign/core/CodeBlock";
import { Collapsible } from "@astryxdesign/core/Collapsible";
import { Divider } from "@astryxdesign/core/Divider";
import { Grid } from "@astryxdesign/core/Grid";
import { Token } from "@astryxdesign/core/Token";
import { Banner } from "@astryxdesign/core/Banner";
import { Table, pixel, proportional } from "@astryxdesign/core/Table";
import { TabList, Tab } from "@astryxdesign/core/TabList";
import { List } from "@astryxdesign/core/List";
import { APIError, type GadgetAccess, type RequestAPI } from "./api";
import {
  type Delivery,
  type GadgetEnvironment,
  type Manifest,
  type ManifestDraft,
  type Product,
  type ProductSummary,
  type Unit,
  batchIdError,
  deliverySentence,
  draftErrors,
  draftInput,
  draftOf,
  limits,
  manifestRows,
  newCommand,
  newEvent,
  gadgetDescriptionError,
  productIdError,
  productNameError,
  unitIdError,
} from "./gadget-manifest";
import {
  ConfirmButton,
  ConnectionStatus,
  DetailRow,
  dateLabel,
  ErrorMessage,
  Page,
  ResourceState,
  useAction,
  useResource,
} from "./ui";

const environments = [
  { label: "Dev", value: "dev" },
  { label: "Production", value: "production" },
];
// The code font through the field's own body-font token, not a rule on Astryx internals.
const mono = {
  "--font-family-body": "var(--font-family-code)",
} as CSSProperties;
const preserve = { whiteSpace: "pre-wrap" as const };
const status = (message?: string) =>
  message ? { type: "error" as const, message } : undefined;

const manifestSummary = (gadget: ProductSummary) => {
  const parts: string[] = [];
  if (gadget.productionManifests)
    parts.push(
      gadget.productionRevision
        ? `Production r${gadget.productionRevision}`
        : "Production",
    );
  if (gadget.devManifests)
    parts.push(gadget.devRevision ? `Dev r${gadget.devRevision}` : "Dev");
  if (!parts.length) return "No manifest yet";
  return gadget.productionManifests
    ? parts.join(" · ")
    : `${parts[0]} · not published`;
};

export function Gadgets({ api }: { api: RequestAPI }) {
  const gadgets = useResource<{ products: ProductSummary[] }>(
    api,
    "/gadget-products",
  );
  return (
    <Page
      title="Your gadgets"
      description="One place per kind of gadget: what the agent should know about it, how it connects, and its official units."
    >
      <HStack>
        <Button
          label="+ Create gadget"
          variant="primary"
          href="/developers/gadgets/new"
        />
      </HStack>
      {gadgets.loading && !gadgets.data && (
        <Text role="status">Loading your gadgets…</Text>
      )}
      {gadgets.error && (
        <Banner
          status="error"
          title="Couldn’t load your gadgets"
          description="The request failed. Nothing was changed. Try again; if it keeps failing, check the API status."
          endContent={
            <Button label="Try again" size="sm" onClick={gadgets.reload} />
          }
        />
      )}
      {gadgets.data &&
        (gadgets.data.products.length ? (
          <Table<ProductSummary>
            data={gadgets.data.products}
            columns={[
              {
                key: "name",
                header: "Gadget",
                width: proportional(2, { minWidth: 120 }),
                renderCell: (gadget) => (
                  <Text weight="semibold">{gadget.name}</Text>
                ),
              },
              {
                key: "id",
                header: "Gadget ID",
                width: proportional(2, { minWidth: 120 }),
                renderCell: (gadget) => <Code>{gadget.id}</Code>,
              },
              {
                key: "devManifests",
                header: "Manifest",
                width: proportional(2, { minWidth: 140 }),
                renderCell: manifestSummary,
              },
              {
                key: "activeKeys",
                header: "Connects with",
                width: proportional(2, { minWidth: 160 }),
                renderCell: (gadget) => (
                  <HStack gap={1} style={{ flexWrap: "wrap" }}>
                    <Token label="Impo app" />
                    {gadget.activeKeys > 0 && (
                      <Token
                        label={`Code · ${gadget.activeKeys} ${gadget.activeKeys === 1 ? "key" : "keys"}`}
                      />
                    )}
                  </HStack>
                ),
              },
              {
                key: "units",
                header: "Units",
                width: pixel(64),
                renderCell: (gadget) => String(gadget.units),
              },
              {
                key: "createdAt",
                header: "",
                width: pixel(120),
                renderCell: (gadget) => (
                  <Button
                    label="Open"
                    variant="ghost"
                    size="sm"
                    href={`/developers/gadgets/${encodeURIComponent(gadget.id)}`}
                  />
                ),
              },
            ]}
          />
        ) : (
          <Card variant="muted">
            <VStack gap={3}>
              <Heading level={2}>Your first gadget starts here.</Heading>
              <Text color="secondary">
                Create a gadget, describe it in its manifest, then connect it:
                in the Impo app over Bluetooth, or with a connection code. The
                quickstart’s virtual lamp needs no hardware.
              </Text>
            </VStack>
          </Card>
        ))}
      <HowGadgetsWork />
    </Page>
  );
}

function HowGadgetsWork() {
  return (
    <VStack gap={4}>
      <Heading level={2}>How a gadget reaches the agent</Heading>
      <Grid columns={{ minWidth: 280 }} gap={4}>
        {[
          [
            "1 · It connects",
            "Over Bluetooth in the Impo app, with no key. When that setup is not possible, with a connection code the user approves on the web; that needs a key from the gadget’s Keys & connections tab.",
          ],
          [
            "2 · The agent learns what it is",
            "From the gadget’s manifest. Official units prove their identity with a per-unit eFuse key; custom firmware declares product_id and works only on your own account.",
          ],
        ].map(([label, description]) => (
          <Card key={label}>
            <VStack gap={2}>
              <Text weight="semibold">{label}</Text>
              <Text type="supporting" color="secondary">
                {description}
              </Text>
            </VStack>
          </Card>
        ))}
      </Grid>
      <Text type="supporting" color="secondary">
        A gadget that matches no manifest still connects and its commands work,
        but the agent gets no instructions for it.
      </Text>
    </VStack>
  );
}

export function CreateGadget({ api }: { api: RequestAPI }) {
  const [id, setId] = useState("");
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  // The API answers a gadget ID owned by someone else with 409 conflict.
  const [taken, setTaken] = useState<string | null>(null);
  const action = useAction();
  const navigate = useNavigate();
  const idError =
    taken === id
      ? `${id} is already used by another gadget. Gadget IDs are unique across Impo.`
      : id
        ? productIdError(id)
        : undefined;
  const nameError = name ? productNameError(name) : undefined;
  const descriptionError = gadgetDescriptionError(description);
  const valid =
    !productIdError(id) &&
    !productNameError(name) &&
    !descriptionError &&
    taken !== id;
  const create = () =>
    void action.run(
      () =>
        api<Product>("/gadget-products", "POST", {
          id,
          name: name.trim(),
          description: description.trim(),
        }).catch((error) => {
          if (
            error instanceof APIError &&
            (error.code === "conflict" || error.code === "product_id_taken")
          )
            setTaken(id);
          throw error;
        }),
      (gadget) => navigate(`/gadgets/${gadget.id}`),
    );
  return (
    <Page
      title="Create a gadget"
      description="One kind of gadget. You describe it in its manifest next; keys and official units come later, only if you need them."
      back={{ label: "All gadgets", href: "/developers/gadgets" }}
    >
      <HStack gap={6} vAlign="start" style={{ flexWrap: "wrap" }}>
        <Card style={{ flex: "2 1 320px" }}>
          <VStack gap={4}>
            <TextInput
              label="Gadget ID"
              description="Also called the model ID. Firmware declares it as product_id."
              value={id}
              onChange={setId}
              isRequired
              status={status(idError)}
              placeholder="e.g. studio-lamp"
              style={mono}
            />
            <TextInput
              label="Name"
              description={`Up to ${limits.productName} characters; you can change it later.`}
              value={name}
              onChange={setName}
              isRequired
              status={status(nameError)}
              placeholder="e.g. Studio Lamp"
            />
            <TextArea
              label="Description"
              description="Optional. People see it when they approve a connection code."
              value={description}
              onChange={setDescription}
              maxLength={limits.gadgetDescription}
              status={status(descriptionError)}
            />
            {taken !== id && <ErrorMessage error={action.error} />}
            <HStack gap={2}>
              <Button
                label="Create gadget"
                variant="primary"
                isDisabled={!valid}
                isLoading={action.busy}
                onClick={create}
              />
              <Button
                label="Cancel"
                variant="ghost"
                isDisabled={action.busy}
                href="/developers/gadgets"
              />
            </HStack>
          </VStack>
        </Card>
        <Card variant="muted" style={{ flex: "1 1 240px" }}>
          <VStack gap={3}>
            <Text weight="semibold">The ID cannot change</Text>
            <Text type="supporting" color="secondary">
              Firmware and factory batches refer to this ID. Choose the name
              your hardware will ship with.
            </Text>
            <Divider />
            <Text type="supporting" weight="semibold">
              In firmware
            </Text>
            <CodeBlock
              code={`product_id = "${id && !productIdError(id) ? id : "studio-lamp"}"`}
              language="python"
              width="100%"
              size="sm"
            />
            <Text type="supporting" color="secondary">
              Until you register official units, only gadgets paired to your own
              account read this gadget’s dev manifest.
            </Text>
          </VStack>
        </Card>
      </HStack>
    </Page>
  );
}

export type GadgetTab = "manifest" | "editor" | "keys" | "units";
const tabs: { value: GadgetTab; label: string; path: string }[] = [
  { value: "manifest", label: "Manifest", path: "" },
  { value: "editor", label: "Edit manifest", path: "/manifest" },
  { value: "keys", label: "Keys & connections", path: "/keys" },
  { value: "units", label: "Official units", path: "/units" },
];

export function GadgetPage({ api, tab }: { api: RequestAPI; tab: GadgetTab }) {
  const { id = "" } = useParams();
  const navigate = useNavigate();
  const resource = useResource<Product>(
    api,
    `/gadget-products/${encodeURIComponent(id)}`,
  );
  const gadget = resource.data;
  const path = `/gadget-products/${encodeURIComponent(id)}`;
  return (
    <Page
      title={gadget?.name || "Gadget"}
      description={
        gadget &&
        `Gadget ID: ${gadget.id}${gadget.description ? ` · ${gadget.description}` : ""}`
      }
      wide={tab === "units"}
      back={{ label: "All gadgets", href: "/developers/gadgets" }}
    >
      <ResourceState {...resource} />
      {gadget && (
        <>
          <TabList
            value={tab}
            onChange={(value) =>
              navigate(
                `/gadgets/${id}${tabs.find((t) => t.value === value)!.path}`,
              )
            }
            hasDivider
          >
            {tabs.map((t) => (
              <Tab key={t.value} value={t.value} label={t.label} />
            ))}
          </TabList>
          {tab === "manifest" && (
            <Manifests
              api={api}
              path={path}
              product={gadget}
              reload={resource.reload}
            />
          )}
          {tab === "editor" && (
            <EditorTab
              api={api}
              path={path}
              product={gadget}
              reload={resource.reload}
            />
          )}
          {tab === "keys" && <KeysAndConnections api={api} path={path} />}
          {tab === "units" && (
            <Units
              api={api}
              path={path}
              product={gadget}
              reload={resource.reload}
            />
          )}
        </>
      )}
    </Page>
  );
}

/** "Dev differs from production: 1 new command, 1 new event." */
function differenceNote(dev: Manifest, production?: Manifest) {
  if (!production) return "Not published to production yet.";
  const count = (n: number, one: string) =>
    `${n} new ${one}${n === 1 ? "" : "s"}`;
  const commands = dev.commands.filter(
    (c) => !production.commands.some((p) => p.name === c.name),
  ).length;
  const events = dev.events.filter(
    (e) => !production.events.some((p) => p.name === e.name),
  ).length;
  const parts = [
    commands ? count(commands, "command") : "",
    events ? count(events, "event") : "",
  ].filter(Boolean);
  return `Dev differs from production: ${parts.length ? parts.join(", ") : "changed descriptions or schemas"}.`;
}

const sameContent = (a: Manifest, b: Manifest) =>
  JSON.stringify([a.systemPrompt, a.commands, a.events]) ===
  JSON.stringify([b.systemPrompt, b.commands, b.events]);

function Manifests({
  api,
  path,
  product,
  reload,
}: {
  api: RequestAPI;
  path: string;
  product: Product;
  reload: () => void;
}) {
  const rows = manifestRows(product);
  const [published, setPublished] = useState<{
    title: string;
    detail: string;
  } | null>(null);
  return (
    <VStack gap={4}>
      <Heading level={2}>Manifests</Heading>
      <Text color="secondary">
        One manifest per lowest firmware version, in a dev and a production
        channel. A gadget reads the manifest with the highest minimum firmware
        not above its own version.
      </Text>
      {published && (
        <Banner
          status="success"
          title={published.title}
          description={published.detail}
          isDismissable
          onDismiss={() => setPublished(null)}
        />
      )}
      {rows.map((row, index) => {
        const current =
          row.dev && row.production && sameContent(row.dev, row.production);
        return (
          <VStack key={row.minFirmware} gap={3}>
            {index > 0 && <Divider />}
            <HStack gap={3} vAlign="center" style={{ flexWrap: "wrap" }}>
              <StackItem size="fill">
                <Heading level={3}>
                  Firmware {row.minFirmware} and later
                </Heading>
              </StackItem>
              {row.dev && (
                <Button
                  label="Edit dev manifest"
                  variant="ghost"
                  size="sm"
                  href={`/developers/gadgets/${encodeURIComponent(product.id)}/manifest?firmware=${encodeURIComponent(row.minFirmware)}`}
                />
              )}
            </HStack>
            {current ? (
              <Text type="supporting" color="secondary">
                Dev revision {row.dev!.revision} · Production revision{" "}
                {row.production!.revision} · identical
              </Text>
            ) : (
              <>
                <Grid columns={{ minWidth: 320 }} gap={4}>
                  <ManifestView channel="Dev" manifest={row.dev} />
                  <ManifestView
                    channel="Production"
                    manifest={row.production}
                  />
                </Grid>
                {row.dev && (
                  <ConfirmButton
                    label="Publish to production"
                    variant="primary"
                    note={differenceNote(row.dev, row.production)}
                    title={`Publish dev revision ${row.dev.revision} to production?`}
                    description={`This copies dev revision ${row.dev.revision} for firmware ${row.minFirmware} and later to production. Production units read it now if connected, or on their next connection.${row.production ? ` Production revision ${row.production.revision} stays in history.` : ""}`}
                    action={() =>
                      api<{ delivery: Delivery }>(
                        `${path}/manifests/publish`,
                        "POST",
                        { minFirmware: row.minFirmware },
                      ).then((value) =>
                        setPublished({
                          title: `Published firmware ${row.minFirmware} to production`,
                          detail: deliverySentence(value.delivery),
                        }),
                      )
                    }
                    done={reload}
                  />
                )}
              </>
            )}
          </VStack>
        );
      })}
      {!rows.length && (
        <Card variant="muted">
          <VStack gap={3}>
            <Heading level={2}>No manifests yet.</Heading>
            <Text color="secondary">
              Fill in the dev manifest editor and save it to dev. Gadgets paired
              to your account read it on their next connection.
            </Text>
            <HStack>
              <Button
                label="Open the editor"
                variant="primary"
                href={`/developers/gadgets/${encodeURIComponent(product.id)}/manifest`}
              />
            </HStack>
          </VStack>
        </Card>
      )}
    </VStack>
  );
}

function EditorTab({
  api,
  path,
  product,
  reload,
}: {
  api: RequestAPI;
  path: string;
  product: Product;
  reload: () => void;
}) {
  const [params, setParams] = useSearchParams();
  const firmware = params.get("firmware");
  const fresh = params.get("new") === "1";
  const rows = manifestRows(product);
  // ?firmware=… edits that dev manifest, ?new=1 starts empty, otherwise the highest dev manifest.
  const from = fresh
    ? undefined
    : (rows.find((row) => row.minFirmware === firmware)?.dev ??
      rows.find((row) => row.dev)?.dev);
  return (
    <ManifestEditor
      key={params.toString()}
      api={api}
      path={path}
      from={from}
      startNew={() => setParams({ new: "1" })}
      saved={reload}
    />
  );
}

const eyebrowStyle = {
  letterSpacing: "0.12em",
  textTransform: "uppercase" as const,
};

function ManifestView({
  channel,
  manifest,
}: {
  channel: string;
  manifest?: Manifest;
}) {
  return (
    <Card>
      <VStack gap={3}>
        <HStack gap={2} vAlign="center">
          <StackItem size="fill">
            <Text weight="semibold">{channel}</Text>
          </StackItem>
          {manifest && (
            <Token
              label={`Revision ${manifest.revision}`}
              color={channel === "Production" ? "green" : "blue"}
            />
          )}
        </HStack>
        {manifest ? (
          <>
            <VStack gap={1}>
              <Text
                type="supporting"
                color="secondary"
                weight="semibold"
                style={eyebrowStyle}
              >
                System prompt
              </Text>
              <Text type="supporting" style={preserve}>
                {manifest.systemPrompt || "None"}
              </Text>
            </VStack>
            <VStack gap={1}>
              <Text
                type="supporting"
                color="secondary"
                weight="semibold"
                style={eyebrowStyle}
              >
                Commands
              </Text>
              {manifest.commands.map((command) => (
                <Text key={command.name} type="supporting">
                  <Code>{command.name}</Code> — {command.description}
                </Text>
              ))}
              {!manifest.commands.length && <Text type="supporting">None</Text>}
            </VStack>
            <VStack gap={1}>
              <Text
                type="supporting"
                color="secondary"
                weight="semibold"
                style={eyebrowStyle}
              >
                Events
              </Text>
              <Text type="supporting">
                {manifest.events.length
                  ? manifest.events.map((event, i) => (
                      <span key={event.name}>
                        {i > 0 && ", "}
                        <Code>{event.name}</Code>
                      </span>
                    ))
                  : "None"}
              </Text>
            </VStack>
            <Collapsible
              defaultIsOpen={false}
              trigger={
                <Text type="supporting" color="secondary">
                  Instructions · derived by Impo, read-only
                </Text>
              }
            >
              <DerivedInstructions text={manifest.instructions} label="" />
            </Collapsible>
          </>
        ) : (
          <Text type="supporting" color="secondary">
            {channel === "Production"
              ? "Not published for this firmware."
              : "No dev manifest for this firmware."}
          </Text>
        )}
      </VStack>
    </Card>
  );
}

function DerivedInstructions({
  text,
  label = "Instructions · derived by Impo, read-only",
}: {
  text: string;
  label?: string;
}) {
  return (
    <VStack gap={1}>
      {label && (
        <Text type="supporting" color="secondary">
          {label}
        </Text>
      )}
      <Card variant="muted" padding={3}>
        <Text
          type="supporting"
          style={{ ...preserve, fontFamily: "var(--font-family-code)" }}
        >
          {text || "(empty)"}
        </Text>
      </Card>
    </VStack>
  );
}

function ManifestEditor({
  api,
  path,
  from,
  startNew,
  saved,
}: {
  api: RequestAPI;
  path: string;
  from?: Manifest;
  startNew: () => void;
  saved: () => void;
}) {
  const [draft, setDraft] = useState<ManifestDraft>(() => draftOf(from));
  const [base, setBase] = useState(from);
  const [attempted, setAttempted] = useState(false);
  const [preview, setPreview] = useState<string | null>(null);
  const [result, setResult] = useState<{
    title: string;
    detail: string;
  } | null>(null);
  const errors = useMemo(() => draftErrors(draft), [draft]);
  const invalid = Object.keys(errors).length > 0;
  const previewing = useAction();
  const saving = useAction();
  // A field shows its error once it has text or after a preview or save attempt.
  const shown = (key: string, value: string) =>
    attempted || value.trim() ? errors[key] : undefined;
  const update = (change: Partial<ManifestDraft>) => {
    setDraft((old) => ({ ...old, ...change }));
    setPreview(null);
    setResult(null);
  };
  const updateRow = <K extends "commands" | "events">(
    kind: K,
    index: number,
    change: Partial<ManifestDraft[K][number]>,
  ) =>
    update({
      [kind]: draft[kind].map((row, i) =>
        i === index ? { ...row, ...change } : row,
      ),
    } as Partial<ManifestDraft>);
  const removeRow = (kind: "commands" | "events", index: number) =>
    update({
      [kind]: draft[kind].filter((_, i) => i !== index),
    } as Partial<ManifestDraft>);
  const submit = (run: () => void) => {
    setAttempted(true);
    if (!invalid) run();
  };
  return (
    <VStack gap={4}>
      <HStack gap={3} vAlign="center" style={{ flexWrap: "wrap" }}>
        <StackItem size="fill">
          <Heading level={2}>Dev manifest editor</Heading>
        </StackItem>
        <Button
          label="Start a new manifest"
          variant="ghost"
          onClick={startNew}
        />
      </HStack>
      <Text color="secondary">
        {base
          ? `Editing from dev revision ${base.revision} · firmware ${base.minFirmware} and later`
          : "A new manifest. Saving creates the dev manifest for its minimum firmware."}
      </Text>
      {result && (
        <Banner
          status="success"
          title={result.title}
          description={result.detail}
        />
      )}
      <TextInput
        label="Minimum firmware"
        description="Dot-separated numbers, such as 0 or 1.2.0."
        value={draft.minFirmware}
        onChange={(minFirmware) => update({ minFirmware })}
        isRequired
        status={status(errors.minFirmware)}
      />
      <TextArea
        label="System prompt"
        description={`What the gadget is and how the agent should use it. ${limits.systemPrompt.toLocaleString("en-US")} characters maximum.`}
        value={draft.systemPrompt}
        onChange={(systemPrompt) => update({ systemPrompt })}
        maxLength={limits.systemPrompt}
        rows={6}
        status={status(errors.systemPrompt)}
      />
      <VStack gap={3}>
        <HStack gap={3} vAlign="center">
          <StackItem size="fill">
            <Heading level={3}>
              Commands · {draft.commands.length} of {limits.commands}
            </Heading>
          </StackItem>
          <Button
            label="Add command"
            size="sm"
            isDisabled={draft.commands.length >= limits.commands}
            onClick={() =>
              update({ commands: [...draft.commands, newCommand()] })
            }
          />
        </HStack>
        <Text type="supporting" color="secondary">
          Every command here must also be registered by the firmware. The agent
          sees only these commands, and Impo checks each call's parameters
          against the schema.
        </Text>
        <ErrorMessage error={errors.commands ?? null} />
        {draft.commands.map((command, i) => (
          <Card key={command.key}>
            <HStack gap={4} vAlign="start" style={{ flexWrap: "wrap" }}>
              <VStack gap={3} style={{ flex: "1 1 280px" }}>
                <TextInput
                  label="Command name"
                  value={command.name}
                  onChange={(name) => updateRow("commands", i, { name })}
                  isRequired
                  placeholder="display.draw_text"
                  status={status(shown(`commands.${i}.name`, command.name))}
                />
                <TextArea
                  label="Description"
                  value={command.description}
                  onChange={(description) =>
                    updateRow("commands", i, { description })
                  }
                  isRequired
                  rows={2}
                  maxLength={limits.commandDescription}
                  status={status(
                    shown(`commands.${i}.description`, command.description),
                  )}
                />
                <HStack gap={2}>
                  <Button
                    label="Remove command"
                    variant="ghost"
                    size="sm"
                    onClick={() => removeRow("commands", i)}
                  />
                </HStack>
              </VStack>
              <VStack gap={3} style={{ flex: "1 1 280px" }}>
                <TextArea
                  label="Parameters (JSON Schema)"
                  description='An object schema. For no parameters, keep {"type": "object", "properties": {}}.'
                  value={command.parameters}
                  onChange={(parameters) =>
                    updateRow("commands", i, { parameters })
                  }
                  rows={6}
                  hasSpellCheck={false}
                  style={mono}
                  status={status(errors[`commands.${i}.parameters`])}
                />
              </VStack>
            </HStack>
          </Card>
        ))}
      </VStack>
      <VStack gap={3}>
        <HStack gap={3} vAlign="center">
          <StackItem size="fill">
            <Heading level={3}>
              Events · {draft.events.length} of {limits.events}
            </Heading>
          </StackItem>
          <Button
            label="Add event"
            size="sm"
            isDisabled={draft.events.length >= limits.events}
            onClick={() => update({ events: [...draft.events, newEvent()] })}
          />
        </HStack>
        <Text type="supporting" color="secondary">
          Events the gadget sends to the agent and what they mean.
        </Text>
        <ErrorMessage error={errors.events ?? null} />
        {draft.events.map((event, i) => (
          <Card key={event.key}>
            <HStack gap={4} vAlign="start" style={{ flexWrap: "wrap" }}>
              <VStack gap={3} style={{ flex: "1 1 280px" }}>
                <TextInput
                  label="Event name"
                  value={event.name}
                  onChange={(name) => updateRow("events", i, { name })}
                  isRequired
                  placeholder="button_pressed"
                  status={status(shown(`events.${i}.name`, event.name))}
                />
                <TextArea
                  label="Description"
                  value={event.description}
                  onChange={(description) =>
                    updateRow("events", i, { description })
                  }
                  isRequired
                  rows={2}
                  maxLength={limits.eventDescription}
                  status={status(
                    shown(`events.${i}.description`, event.description),
                  )}
                />
                <HStack gap={2}>
                  <Button
                    label="Remove event"
                    variant="ghost"
                    size="sm"
                    onClick={() => removeRow("events", i)}
                  />
                </HStack>
              </VStack>
              <VStack gap={3} style={{ flex: "1 1 280px" }}>
                <TextArea
                  label="Data (JSON Schema)"
                  isOptional
                  description="Leave empty when the event carries no data."
                  value={event.data}
                  onChange={(data) => updateRow("events", i, { data })}
                  rows={4}
                  hasSpellCheck={false}
                  style={mono}
                  status={status(errors[`events.${i}.data`])}
                />
              </VStack>
            </HStack>
          </Card>
        ))}
      </VStack>
      {attempted && invalid && (
        <Text role="alert" weight="semibold">
          Fix the highlighted fields before you preview or save.
        </Text>
      )}
      <ErrorMessage error={previewing.error || saving.error} />
      <HStack gap={2} vAlign="center" style={{ flexWrap: "wrap" }}>
        <Button
          label="Preview instructions"
          isLoading={previewing.busy}
          onClick={() =>
            submit(
              () =>
                void previewing.run(
                  () =>
                    api<{ instructions: string }>(
                      `${path}/manifests/preview`,
                      "POST",
                      draftInput(draft),
                    ),
                  (value) => setPreview(value.instructions),
                ),
            )
          }
        />
        <Button
          label="Save to dev"
          variant="primary"
          isLoading={saving.busy}
          onClick={() =>
            submit(
              () =>
                void saving.run(
                  () =>
                    api<{ manifest: Manifest; delivery: Delivery }>(
                      `${path}/manifests/dev`,
                      "PUT",
                      draftInput(draft),
                    ),
                  (value) => {
                    setBase(value.manifest);
                    setResult({
                      title: `Saved dev revision ${value.manifest.revision}`,
                      detail: `For firmware ${value.manifest.minFirmware} and later. ${deliverySentence(value.delivery)} Production is unchanged until you publish.`,
                    });
                    saved();
                  },
                ),
            )
          }
        />
        <Text type="supporting" color="secondary">
          Saving affects only dev. Production changes when you publish.
        </Text>
      </HStack>
      {preview !== null && (
        <DerivedInstructions
          text={preview}
          label="Preview · instructions Impo derives from this draft"
        />
      )}
    </VStack>
  );
}

function Units({
  api,
  path,
  product,
  reload,
}: {
  api: RequestAPI;
  path: string;
  product: Product;
  reload: () => void;
}) {
  const [batchId, setBatchId] = useState("");
  const [environment, setEnvironment] = useState<GadgetEnvironment>("dev");
  const [batchKey, setBatchKey] = useState<{ id: string; key: string } | null>(
    null,
  );
  const active = product.batches.filter((batch) => !batch.revokedAt);
  const [unitId, setUnitId] = useState("");
  const [unitBatch, setUnitBatch] = useState(active[0]?.id ?? "");
  const [registered, setRegistered] = useState<string | null>(null);
  const creating = useAction();
  const registering = useAction();
  const normalizedUnit = unitId.trim().toLowerCase().replaceAll(/[:-]/g, "");
  const units = product.batches.flatMap((batch) => batch.units);
  const batchOptions = active.map((batch) => ({
    label: `${batch.id} · ${batch.environment === "dev" ? "Dev" : "Production"}`,
    value: batch.id,
  }));
  return (
    <VStack gap={4}>
      <Heading level={2}>Batches and units</Heading>
      <Text color="secondary">
        Official units are made in batches. A batch's key derives each unit's
        eFuse key at the factory. A unit reads the manifest of its batch's
        environment.
      </Text>
      {batchKey && (
        <Banner
          status="warning"
          title={`Save the key for batch ${batchKey.id}`}
          description="This key is shown once and Impo cannot show it again. Store it in your factory provisioning system before leaving this page."
          endContent={
            <Button
              label="I saved it"
              variant="ghost"
              size="sm"
              onClick={() => setBatchKey(null)}
            />
          }
        />
      )}
      {batchKey && (
        <HStack gap={2} vAlign="end" style={{ flexWrap: "wrap" }}>
          <StackItem size="fill">
            <TextInput
              label="Batch key"
              value={batchKey.key}
              isReadOnly
              style={mono}
            />
          </StackItem>
          <Button
            label="Copy key"
            clickAction={async () => {
              await navigator.clipboard.writeText(batchKey.key);
            }}
          />
        </HStack>
      )}
      <HStack gap={4} vAlign="stretch" style={{ flexWrap: "wrap" }}>
        <Card style={{ flex: "1 1 320px" }}>
          <VStack gap={3}>
            <Heading level={3}>Create a batch</Heading>
            <VStack gap={3}>
              <StackItem size="fill">
                <TextInput
                  label="Batch ID"
                  value={batchId}
                  onChange={setBatchId}
                  placeholder="e.g. studio-lamp-2026.10-a"
                  status={status(batchId ? batchIdError(batchId) : undefined)}
                />
              </StackItem>
              <Selector
                label="Environment"
                options={environments}
                value={environment}
                onChange={(value) => setEnvironment(value as GadgetEnvironment)}
              />
            </VStack>
            <ErrorMessage error={creating.error} />
            <HStack gap={2}>
              <Button
                label="Create batch"
                variant="primary"
                isLoading={creating.busy}
                isDisabled={!!batchIdError(batchId) || !!batchKey}
                onClick={() =>
                  void creating.run(
                    () =>
                      api<{ batch: { id: string }; batchKey: string }>(
                        `${path}/batches`,
                        "POST",
                        { id: batchId, environment },
                      ),
                    (value) => {
                      setBatchKey({ id: value.batch.id, key: value.batchKey });
                      setUnitBatch(value.batch.id);
                      setBatchId("");
                      reload();
                    },
                  )
                }
              />
            </HStack>
          </VStack>
        </Card>
        <Card style={{ flex: "1 1 320px" }}>
          <VStack gap={3}>
            <Heading level={3}>Register a unit</Heading>
            {active.length ? (
              <>
                <VStack gap={3}>
                  <StackItem size="fill">
                    <TextInput
                      label="Unit ID"
                      description="The chip's factory MAC, 12 lowercase hex digits."
                      value={unitId}
                      onChange={(value) => {
                        setUnitId(value);
                        setRegistered(null);
                      }}
                      placeholder="70af096dc5a8"
                      style={mono}
                      status={status(
                        unitId ? unitIdError(normalizedUnit) : undefined,
                      )}
                    />
                  </StackItem>
                  <Selector
                    label="Batch"
                    options={batchOptions}
                    value={unitBatch}
                    onChange={(value) => setUnitBatch(value as string)}
                  />
                </VStack>
                <ErrorMessage error={registering.error} />
                {registered && <Text role="status">{registered}</Text>}
                <HStack gap={2}>
                  <Button
                    label="Register unit"
                    variant="primary"
                    isLoading={registering.busy}
                    isDisabled={!!unitIdError(normalizedUnit) || !unitBatch}
                    onClick={() =>
                      void registering.run(
                        () =>
                          api<Unit>(`${path}/units`, "POST", {
                            unitId: normalizedUnit,
                            batchId: unitBatch,
                          }),
                        (unit) => {
                          setRegistered(
                            `Registered ${unit.unitId} in ${unit.batchId}.`,
                          );
                          setUnitId("");
                          reload();
                        },
                      )
                    }
                  />
                </HStack>
              </>
            ) : (
              <Text color="secondary">Create a batch first.</Text>
            )}
          </VStack>
        </Card>
      </HStack>
      {units.length > 0 && (
        <HStack gap={2} vAlign="center" style={{ flexWrap: "wrap" }}>
          <StackItem size="fill">
            <Heading level={3}>Units · {units.length}</Heading>
          </StackItem>
          {product.batches.map((batch) => (
            <Token
              key={batch.id}
              label={`${batch.id} · ${batch.units.length}`}
              color={
                batch.revokedAt
                  ? "default"
                  : batch.environment === "dev"
                    ? "blue"
                    : "green"
              }
            />
          ))}
        </HStack>
      )}
      {units.length ? (
        <Table<Unit>
          data={units}
          density="compact"
          columns={[
            {
              key: "unitId",
              header: "Unit",
              width: proportional(1),
              renderCell: (unit) => <Code>{unit.unitId}</Code>,
            },
            {
              key: "batchId",
              header: "Batch",
              width: proportional(1),
            },
            {
              key: "environment",
              header: "Environment",
              width: proportional(1),
              renderCell: (unit) =>
                unit.environment === "dev" ? "Dev" : "Production",
            },
            {
              key: "accountSubject",
              header: "Account",
              width: proportional(1),
              renderCell: (unit) => unit.accountSubject ?? "—",
            },
            {
              key: "nodeId",
              header: "Node",
              width: proportional(1),
              renderCell: (unit) => unit.nodeId ?? "—",
            },
            {
              key: "firmwareVersion",
              header: "Firmware",
              width: proportional(1),
              renderCell: (unit) => unit.firmwareVersion ?? "—",
            },
            {
              key: "attestedAt",
              header: "Attested",
              width: proportional(1),
              renderCell: (unit) => dateLabel(unit.attestedAt),
            },
            {
              key: "revokedAt",
              header: "Revoked",
              width: proportional(1),
              renderCell: (unit) =>
                unit.revokedAt ? (
                  dateLabel(unit.revokedAt)
                ) : (
                  <ConfirmButton
                    label="Revoke"
                    title={`Revoke unit ${unit.unitId}?`}
                    description={`Unit ${unit.unitId} is refused from its next connection. This cannot be undone; a replacement unit needs a new registration.`}
                    action={() =>
                      api(
                        `${path}/units/${encodeURIComponent(unit.unitId)}/revoke`,
                        "POST",
                      )
                    }
                    done={reload}
                  />
                ),
            },
          ]}
        />
      ) : (
        <Text color="secondary">No units registered yet.</Text>
      )}
    </VStack>
  );
}

function KeysAndConnections({ api, path }: { api: RequestAPI; path: string }) {
  const resource = useResource<GadgetAccess>(api, `${path}/access`);
  const [keyName, setKeyName] = useState("");
  const [secret, setSecret] = useState<string | null>(null);
  const [diagnostics, setDiagnostics] = useState<{
    name: string;
    value: unknown;
  } | null>(null);
  const action = useAction();
  const inspect = useAction();
  const data = resource.data;
  const reload = resource.reload;
  return (
    <VStack gap={6}>
      <Banner
        status="success"
        title="Only for setup without the Impo app"
        description="Gadgets set up over Bluetooth in the Impo app need no key. Use a key when your gadget or software cannot use that setup: it shows the user a connection code, and the user approves it on the web."
      />
      <ResourceState {...resource} />
      {data && (
        <>
          <VStack gap={3}>
            <Heading level={2}>API keys</Heading>
            <Text color="secondary">
              Keys start connection requests for this gadget. Keep them on your
              server, never in firmware or browser code.
            </Text>
            {secret && (
              <Banner
                status="info"
                title="Save your API key"
                description="This key is shown once. Impo cannot show it again."
              >
                <HStack gap={2} vAlign="end" style={{ flexWrap: "wrap" }}>
                  <StackItem size="fill">
                    <TextInput
                      label="New API key"
                      value={secret}
                      isReadOnly
                      style={mono}
                    />
                  </StackItem>
                  <Button
                    label="Copy key"
                    clickAction={async () => {
                      await navigator.clipboard.writeText(secret);
                    }}
                  />
                  <Button
                    label="I saved it"
                    variant="primary"
                    onClick={() => setSecret(null)}
                  />
                </HStack>
              </Banner>
            )}
            <HStack gap={2} vAlign="end" style={{ flexWrap: "wrap" }}>
              <StackItem size="fill">
                <TextInput
                  label="Key name"
                  value={keyName}
                  onChange={setKeyName}
                  placeholder="e.g. Production server"
                />
              </StackItem>
              <Button
                label="Generate key"
                isLoading={action.busy}
                isDisabled={!keyName.trim() || keyName.length > 80 || !!secret}
                onClick={() =>
                  void action.run(
                    () =>
                      api<{ token: string }>(`${path}/keys`, "POST", {
                        name: keyName.trim(),
                      }),
                    (value) => {
                      setSecret(value.token);
                      setKeyName("");
                      reload();
                    },
                  )
                }
              />
            </HStack>
            <ErrorMessage error={action.error} />
            {data.keys.length ? (
              <Card padding={0}>
                <List hasDividers>
                  {data.keys.map((key) => (
                    <DetailRow
                      key={key.id}
                      label={key.name}
                      description={`${key.prefix}… · ${key.revokedAt ? `Revoked ${dateLabel(key.revokedAt)}` : `Last used: ${dateLabel(key.lastUsedAt)}`}`}
                      endContent={
                        key.revokedAt ? (
                          <Token label="Revoked" />
                        ) : (
                          <ConfirmButton
                            label="Revoke key"
                            title={`Revoke ${key.name}?`}
                            description="This blocks new and pending connections. Existing paired devices stay connected; disconnect them separately."
                            action={() =>
                              api(`${path}/keys/${key.id}`, "DELETE")
                            }
                            done={reload}
                          />
                        )
                      }
                    />
                  ))}
                </List>
              </Card>
            ) : (
              <Text color="secondary">
                No keys yet. Generate one to run the quickstart.
              </Text>
            )}
          </VStack>
          <VStack gap={3}>
            <HStack gap={3} vAlign="center">
              <StackItem size="fill">
                <Heading level={2}>Connections</Heading>
              </StackItem>
              <Button
                label="Refresh"
                variant="ghost"
                size="sm"
                onClick={reload}
              />
            </HStack>
            {data.connections.length ? (
              <Card padding={0}>
                <List hasDividers>
                  {data.connections.map((connection) => (
                    <DetailRow
                      key={connection.id}
                      label={connection.name}
                      description={`Requested ${dateLabel(connection.createdAt)}`}
                      endContent={
                        <HStack
                          gap={2}
                          vAlign="center"
                          style={{ flexWrap: "wrap" }}
                        >
                          <ConnectionStatus connection={connection} />
                          {connection.decision === "approved" &&
                            connection.credentialsIssuedAt && (
                              <Button
                                label="Inspect"
                                aria-label={`Inspect ${connection.name}`}
                                variant="ghost"
                                size="sm"
                                isLoading={inspect.busy}
                                onClick={() =>
                                  void inspect.run(
                                    () =>
                                      api(
                                        `${path}/connections/${connection.id}`,
                                      ),
                                    (value) =>
                                      setDiagnostics({
                                        name: connection.name,
                                        value,
                                      }),
                                  )
                                }
                              />
                            )}
                          {connection.decision !== "revoked" && (
                            <ConfirmButton
                              label="Disconnect"
                              title={`Disconnect ${connection.name}?`}
                              description="This revokes the connection and its device credentials."
                              action={() =>
                                api(
                                  `${path}/connections/${connection.id}`,
                                  "DELETE",
                                )
                              }
                              done={() => {
                                setDiagnostics(null);
                                reload();
                              }}
                            />
                          )}
                        </HStack>
                      }
                    />
                  ))}
                </List>
              </Card>
            ) : (
              <Text color="secondary">
                No connections yet. Run the quickstart with an API key to
                connect your first device.
              </Text>
            )}
            <ErrorMessage error={inspect.error} />
            {diagnostics && (
              <CodeBlock
                title={`${diagnostics.name} · gateway status`}
                code={JSON.stringify(diagnostics.value, null, 2)}
                language="json"
                width="100%"
                isWrapped
              />
            )}
          </VStack>
          <VStack gap={3}>
            <Heading level={2}>Activity</Heading>
            <Text color="secondary">
              The latest 100 key and connection actions for this gadget. Keys
              and user conversations are never included.
            </Text>
            {data.activity.length ? (
              <Table<GadgetAccess["activity"][number]>
                data={data.activity}
                density="compact"
                columns={[
                  {
                    key: "action",
                    header: "Action",
                    width: proportional(1),
                    renderCell: (event) => event.action.replaceAll(".", " · "),
                  },
                  { key: "label", header: "Detail", width: proportional(1) },
                  {
                    key: "createdAt",
                    header: "When",
                    width: proportional(1),
                    renderCell: (event) => dateLabel(event.createdAt),
                  },
                ]}
              />
            ) : (
              <Text color="secondary">No activity yet.</Text>
            )}
          </VStack>
        </>
      )}
    </VStack>
  );
}
