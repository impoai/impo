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
import { type RequestAPI } from "./api";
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
  newScenario,
  productNameError,
  unitIdError,
} from "./gadget-manifest";
import {
  ConfirmButton,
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

const manifestSummary = (product: ProductSummary) => {
  const parts: string[] = [];
  if (product.productionManifests)
    parts.push(
      product.productionRevision
        ? `Production r${product.productionRevision}`
        : "Production",
    );
  if (product.devManifests)
    parts.push(product.devRevision ? `Dev r${product.devRevision}` : "Dev");
  if (!parts.length) return "No manifest yet";
  return product.productionManifests
    ? parts.join(" · ")
    : `${parts[0]} · not published`;
};

export function Products({ api }: { api: RequestAPI }) {
  const products = useResource<{ products: ProductSummary[] }>(
    api,
    "/gadget-products",
  );
  return (
    <Page
      title="Your products"
      description="One product per kind of gadget: the manifest that tells the agent what it is, and the batches and units you manufacture."
    >
      <HStack>
        <Button
          label="+ Create product"
          variant="primary"
          href="/developers/products/new"
        />
      </HStack>
      {products.loading && !products.data && (
        <Text role="status">Loading your products…</Text>
      )}
      {products.error && (
        <Banner
          status="error"
          title="Couldn’t load your products"
          description="The request failed. Nothing was changed. Try again; if it keeps failing, check the API status."
          endContent={
            <Button label="Try again" size="sm" onClick={products.reload} />
          }
        />
      )}
      {products.data &&
        (products.data.products.length ? (
          <Table<ProductSummary>
            data={products.data.products}
            columns={[
              {
                key: "name",
                header: "Product",
                width: proportional(2, { minWidth: 120 }),
                renderCell: (product) => (
                  <Text weight="semibold">{product.name}</Text>
                ),
              },
              {
                key: "id",
                header: "Product ID",
                width: proportional(2, { minWidth: 120 }),
                renderCell: (product) => <Code>{product.id}</Code>,
              },
              {
                key: "devManifests",
                header: "Manifest",
                width: proportional(2, { minWidth: 160 }),
                renderCell: manifestSummary,
              },
              {
                key: "units",
                header: "Units",
                width: pixel(64),
                renderCell: (product) => String(product.units),
              },
              {
                key: "createdAt",
                header: "",
                width: pixel(120),
                renderCell: (product) => (
                  <Button
                    label="Open"
                    variant="ghost"
                    size="sm"
                    href={`/developers/products/${encodeURIComponent(product.id)}`}
                  />
                ),
              },
            ]}
          />
        ) : (
          <Card variant="muted">
            <VStack gap={3}>
              <Heading level={2}>Your first product starts here.</Heading>
              <Text color="secondary">
                Create a product, write its manifest, then connect a development
                board or the virtual lamp. The quickstart’s virtual lamp needs
                no hardware.
              </Text>
            </VStack>
          </Card>
        ))}
      <HowDevicesWork />
    </Page>
  );
}

/** The two ways a device joins an account, and which manifest it reads. */
export function HowDevicesWork() {
  return (
    <VStack gap={4}>
      <Heading level={2}>How a device reaches the agent</Heading>
      <Grid columns={{ minWidth: 280 }} gap={4}>
        {[
          [
            "Development board",
            "Build the Gadget SDK firmware with your product ID (CONFIG_GADGET_PRODUCT_ID), flash it, and set the board up in the Impo app on your own account. It declares the product and reads its dev manifest. No API key and no pairing.json.",
          ],
          [
            "Program on your computer",
            "For a device without Bluetooth setup, such as the virtual lamp: pair uses your API key on your computer to create tokens for that one device (pairing.json). The program connects with those tokens, never with your key, and reads the dev manifest.",
          ],
          [
            "Official unit",
            "Carries a per-unit eFuse key from one of your batches. Its user sets it up in the Impo app; it proves its identity on every connection and reads the manifest of its batch’s environment.",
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
      <FirmwareExample />
    </VStack>
  );
}

/** Explains how a device picks a manifest by firmware version. */
export function FirmwareExample() {
  return (
    <Card variant="muted">
      <VStack gap={3}>
        <Text weight="semibold">Which manifest a device reads</Text>
        <Text type="supporting" color="secondary">
          Each channel (dev and production) holds one manifest per minimum
          firmware version. A device reads the manifest with the highest minimum
          firmware that is not above its own version.
        </Text>
        <Table<{ version: string; reads: string }>
          data={[
            {
              version: "0.9",
              reads: "No manifest: the agent gets no instructions",
            },
            { version: "1.0.0, 1.1.4", reads: "The 1.0 manifest" },
            { version: "1.2.0, 1.3.1", reads: "The 1.2 manifest" },
          ]}
          density="compact"
          columns={[
            {
              key: "version",
              header: "Studio Lamp firmware",
              width: proportional(1),
              renderCell: (row) => <Code>{row.version}</Code>,
            },
            {
              key: "reads",
              header: "With manifests for 1.0 and 1.2, it reads",
              width: proportional(2),
            },
          ]}
        />
        <Text type="supporting" color="secondary">
          A device with no matching manifest still connects and its commands
          work, but the agent gets no instructions for it.
        </Text>
      </VStack>
    </Card>
  );
}

export function CreateProduct({ api }: { api: RequestAPI }) {
  const [name, setName] = useState("");
  const action = useAction();
  const navigate = useNavigate();
  const nameError = name ? productNameError(name) : undefined;
  const valid = !productNameError(name);
  const create = () =>
    void action.run(
      () => api<Product>("/gadget-products", "POST", { name: name.trim() }),
      (product) => navigate(`/products/${product.id}`),
    );
  return (
    <Page
      title="Create a product"
      description="One kind of gadget. You write its manifest next; batches and units come later, when you manufacture."
      back={{ label: "All products", href: "/developers/products" }}
    >
      <HStack gap={6} vAlign="start" style={{ flexWrap: "wrap" }}>
        <Card style={{ flex: "2 1 320px" }}>
          <VStack gap={4}>
            <TextInput
              label="Name"
              description={`Up to ${limits.productName} characters; you can rename it later.`}
              value={name}
              onChange={setName}
              isRequired
              status={status(nameError)}
              onEnter={() => {
                if (valid && !action.busy) create();
              }}
              placeholder="e.g. Studio Lamp"
            />
            <ErrorMessage error={action.error} />
            <HStack gap={2}>
              <Button
                label="Create product"
                variant="primary"
                isDisabled={!valid}
                isLoading={action.busy}
                onClick={create}
              />
              <Button
                label="Cancel"
                variant="ghost"
                isDisabled={action.busy}
                href="/developers/products"
              />
            </HStack>
          </VStack>
        </Card>
        <Card variant="muted" style={{ flex: "1 1 240px" }}>
          <VStack gap={3}>
            <Text weight="semibold">Impo assigns the product ID</Text>
            <Text type="supporting" color="secondary">
              When you create the product, Impo gives it a permanent ID, a UUID.
              Firmware declares that ID as product_id, and batches refer to it.
              The name is only a label: you can change it, and it does not need
              to be unique.
            </Text>
            <Divider />
            <Text type="supporting" weight="semibold">
              In firmware
            </Text>
            <CodeBlock
              code={'CONFIG_GADGET_PRODUCT_ID="<your product ID>"'}
              language="bash"
              width="100%"
              size="sm"
            />
            <Text type="supporting" color="secondary">
              Until you register official units, only your own development
              devices read this product, and they read its dev manifest.
            </Text>
          </VStack>
        </Card>
      </HStack>
    </Page>
  );
}

/** The product's permanent ID, with a button to copy it into firmware or a manifest file. */
function ProductID({ id }: { id: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <HStack gap={2} vAlign="center" style={{ flexWrap: "wrap" }}>
      <Text type="supporting" color="secondary">
        Product ID
      </Text>
      <Code>{id}</Code>
      <Button
        label={copied ? "Copied" : "Copy"}
        size="sm"
        variant="ghost"
        onClick={() =>
          void navigator.clipboard.writeText(id).then(() => setCopied(true))
        }
      />
    </HStack>
  );
}

export type ProductTab = "manifest" | "editor" | "units";
const tabs: { value: ProductTab; label: string; path: string }[] = [
  { value: "manifest", label: "Manifest", path: "" },
  { value: "editor", label: "Edit manifest", path: "/manifest" },
  { value: "units", label: "Batches & units", path: "/units" },
];

export function ProductPage({
  api,
  tab,
}: {
  api: RequestAPI;
  tab: ProductTab;
}) {
  const { id = "" } = useParams();
  const navigate = useNavigate();
  const resource = useResource<Product>(
    api,
    `/gadget-products/${encodeURIComponent(id)}`,
  );
  const product = resource.data;
  const path = `/gadget-products/${encodeURIComponent(id)}`;
  return (
    <Page
      title={product?.name || "Product"}
      wide={tab === "units"}
      back={{ label: "All products", href: "/developers/products" }}
    >
      <ResourceState {...resource} />
      {product && (
        <>
          <ProductID id={product.id} />
          <Rename
            key={product.name}
            api={api}
            path={path}
            name={product.name}
            done={resource.reload}
          />
          <TabList
            value={tab}
            onChange={(value) =>
              navigate(
                `/products/${id}${tabs.find((t) => t.value === value)!.path}`,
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
              product={product}
              reload={resource.reload}
            />
          )}
          {tab === "editor" && (
            <EditorTab
              api={api}
              path={path}
              product={product}
              reload={resource.reload}
            />
          )}
          {tab === "units" && (
            <Units
              api={api}
              path={path}
              product={product}
              reload={resource.reload}
            />
          )}
        </>
      )}
    </Page>
  );
}

/** Renaming changes what developers and diagnostics show; the product ID stays. */
function Rename({
  api,
  path,
  name,
  done,
}: {
  api: RequestAPI;
  path: string;
  name: string;
  done: () => void;
}) {
  const [editing, setEditing] = useState(false);
  const [value, setValue] = useState(name);
  const action = useAction();
  const error = productNameError(value);
  if (!editing)
    return (
      <HStack>
        <Button
          label="Rename"
          variant="ghost"
          size="sm"
          onClick={() => setEditing(true)}
        />
      </HStack>
    );
  return (
    <Card>
      <VStack gap={3}>
        <TextInput
          label="Name"
          description={`Up to ${limits.productName} characters. The product ID does not change.`}
          value={value}
          onChange={setValue}
          status={status(value ? error : undefined)}
        />
        <ErrorMessage error={action.error} />
        <HStack gap={2}>
          <Button
            label="Save name"
            variant="primary"
            isLoading={action.busy}
            isDisabled={!!error || value.trim() === name}
            onClick={() =>
              void action.run(
                () => api(path, "PATCH", { name: value.trim() }),
                () => {
                  setEditing(false);
                  done();
                },
              )
            }
          />
          <Button
            label="Cancel"
            variant="ghost"
            isDisabled={action.busy}
            onClick={() => {
              setValue(name);
              setEditing(false);
            }}
          />
        </HStack>
      </VStack>
    </Card>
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
  const scenarios = (dev.scenarios ?? []).filter(
    (s) => !(production.scenarios ?? []).some((p) => p.name === s.name),
  ).length;
  const parts = [
    commands ? count(commands, "command") : "",
    events ? count(events, "event") : "",
    scenarios ? count(scenarios, "scenario") : "",
  ].filter(Boolean);
  return `Dev differs from production: ${parts.length ? parts.join(", ") : "changed instructions, descriptions or schemas"}.`;
}

const sameContent = (a: Manifest, b: Manifest) =>
  JSON.stringify([a.systemPrompt, a.commands, a.events, a.scenarios ?? []]) ===
  JSON.stringify([b.systemPrompt, b.commands, b.events, b.scenarios ?? []]);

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
        One manifest per minimum firmware version, in a dev and a production
        channel. A device reads the manifest with the highest minimum firmware
        not above its own version: with manifests for 1.0 and 1.2, a lamp on
        firmware 1.1.4 reads the 1.0 manifest and a lamp on 1.2.0 reads the 1.2
        manifest.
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
                  href={`/developers/products/${encodeURIComponent(product.id)}/manifest?firmware=${encodeURIComponent(row.minFirmware)}`}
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
                    description={`This copies dev revision ${row.dev.revision} for firmware ${row.minFirmware} and later to production. Official units in production read it now if connected, or on their next connection.${row.production ? ` Production revision ${row.production.revision} stays in history.` : ""}`}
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
                href={`/developers/products/${encodeURIComponent(product.id)}/manifest`}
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
            <VStack gap={2}>
              <Text
                type="supporting"
                color="secondary"
                weight="semibold"
                style={eyebrowStyle}
              >
                Scenarios
              </Text>
              {(manifest.scenarios ?? []).map((scenario) => (
                <VStack key={scenario.name} gap={1}>
                  <Text type="supporting" weight="semibold">
                    {scenario.name}
                  </Text>
                  <Text type="supporting" style={preserve}>
                    When: {scenario.when}
                  </Text>
                  <Text type="supporting" style={preserve}>
                    {scenario.instructions}
                  </Text>
                </VStack>
              ))}
              {!manifest.scenarios?.length && (
                <Text type="supporting">None</Text>
              )}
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
  const updateRow = <K extends "commands" | "events" | "scenarios">(
    kind: K,
    index: number,
    change: Partial<ManifestDraft[K][number]>,
  ) =>
    update({
      [kind]: draft[kind].map((row, i) =>
        i === index ? { ...row, ...change } : row,
      ),
    } as Partial<ManifestDraft>);
  const removeRow = (
    kind: "commands" | "events" | "scenarios",
    index: number,
  ) =>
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
        description={`The gadget's identity and general operating rules. Put goal-specific behavior in Scenarios below. ${limits.systemPrompt.toLocaleString("en-US")} characters maximum.`}
        value={draft.systemPrompt}
        onChange={(systemPrompt) => update({ systemPrompt })}
        maxLength={limits.systemPrompt}
        rows={6}
        status={status(errors.systemPrompt)}
      />
      <VStack gap={3}>
        <HStack gap={3} vAlign="center" wrap="wrap">
          <StackItem size="fill">
            <Heading level={3}>
              Scenarios · {draft.scenarios.length} of {limits.scenarios}
            </Heading>
          </StackItem>
          <Button
            label="Add scenario"
            size="sm"
            isDisabled={draft.scenarios.length >= limits.scenarios}
            onClick={() =>
              update({ scenarios: [...draft.scenarios, newScenario()] })
            }
          />
        </HStack>
        <Text type="supporting" color="secondary">
          Describe when and how the agent should combine this gadget's
          capabilities for a goal, including when to stop and what to deliver.
        </Text>
        <ErrorMessage error={errors.scenarios ?? null} />
        {!draft.scenarios.length && (
          <Text type="supporting" color="secondary">
            No scenarios yet.
          </Text>
        )}
        {draft.scenarios.map((scenario, i) => (
          <VStack key={scenario.key} gap={3}>
            <Divider />
            <TextInput
              label="Scenario name"
              value={scenario.name}
              onChange={(name) => updateRow("scenarios", i, { name })}
              isRequired
              status={status(shown(`scenarios.${i}.name`, scenario.name))}
            />
            <TextArea
              label="When to apply"
              description="The user goal or situation that makes this scenario relevant."
              value={scenario.when}
              onChange={(when) => updateRow("scenarios", i, { when })}
              isRequired
              rows={2}
              maxLength={limits.scenarioWhen}
              status={status(shown(`scenarios.${i}.when`, scenario.when))}
            />
            <TextArea
              label="Scenario instructions"
              description="How to use the available capabilities, judge the result, stop, finish any cleanup and deliver the outcome."
              value={scenario.instructions}
              onChange={(instructions) =>
                updateRow("scenarios", i, { instructions })
              }
              isRequired
              rows={5}
              maxLength={limits.scenarioInstructions}
              status={status(
                shown(`scenarios.${i}.instructions`, scenario.instructions),
              )}
            />
            <HStack gap={2}>
              <Button
                label="Remove scenario"
                variant="ghost"
                size="sm"
                onClick={() => removeRow("scenarios", i)}
              />
            </HStack>
          </VStack>
        ))}
      </VStack>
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
        Official units are made in batches. A batch’s key derives each unit’s
        eFuse key at the factory; its user sets the unit up in the Impo app, and
        the unit reads the manifest of its batch’s environment. Create batches
        here; units can also be registered with an API key.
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
