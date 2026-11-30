// Copyright (c) Meta Platforms, Inc. and affiliates.
// Adapted from the Astryx technical documentation template.
import { VStack, HStack } from "@astryxdesign/core/Stack";
import { Text, Heading } from "@astryxdesign/core/Text";
import { Button } from "@astryxdesign/core/Button";
import { CodeBlock } from "@astryxdesign/core/CodeBlock";
import { List, ListItem } from "@astryxdesign/core/List";
import { Divider } from "@astryxdesign/core/Divider";
import { Card } from "@astryxdesign/core/Card";
import { Grid } from "@astryxdesign/core/Grid";
import { Table, proportional } from "@astryxdesign/core/Table";
import { Code } from "@astryxdesign/core/Code";
import { FirmwareExample } from "./Products";
import { Page } from "./ui";

const skillRepo = "https://github.com/impoai/impo-developer-skills";
const skillFiles = `${skillRepo}/tree/main/skills/impo-gadget-developer`;
const skillInstall = `# Claude Code
/plugin marketplace add impoai/impo-developer-skills
/plugin install impo-developer@impo

# Any agent that reads SKILL.md: copy the skill into your project
git clone https://github.com/impoai/impo-developer-skills
cp -R impo-developer-skills/skills/impo-gadget-developer .claude/skills/

# The skill reads your key from the environment; never paste it into a chat
export IMPO_API_KEY=impo_dev_…`;
const productExample = "6f1c2b9e-4a7d-4e2b-9c1a-3d5e7f9a1b2c";
const manifestFile = `{
  "product": "${productExample}",
  "minFirmware": "0",
  "systemPrompt": "Studio Lamp is a virtual desk lamp.",
  "scenarios": [
    {
      "name": "Focused work",
      "when": "The user starts or finishes focused work.",
      "instructions": "Turn the lamp on when work starts and off when work finishes. Report the confirmed result."
    }
  ],
  "commands": [
    {
      "name": "lamp.set",
      "description": "Turn the studio lamp on or off.",
      "parameters": {
        "type": "object",
        "properties": { "on": { "type": "boolean" } },
        "required": ["on"]
      }
    }
  ],
  "events": []
}`;

/** One step of the quickstart: what to ask the agent, and the commands it runs. */
function AgentStep({ prompt, commands }: { prompt: string; commands: string }) {
  return (
    <VStack gap={2}>
      <Card variant="muted">
        <HStack gap={2} vAlign="center" style={{ flexWrap: "wrap" }}>
          <Text type="supporting" color="secondary">
            Ask your agent
          </Text>
          <Text>“{prompt}”</Text>
        </HStack>
      </Card>
      <CodeBlock
        title="What it runs"
        code={commands}
        language="bash"
        width="100%"
        isWrapped
      />
    </VStack>
  );
}

const credentials: { property: string; key: string; tokens: string }[] = [
  {
    property: "What it is",
    key: "A secret starting impo_dev_ that you generate on the API keys page. Shown once.",
    tokens: "An access_token and a refresh_token in pairing.json, created for one program on a computer when you call pair (POST /pairings) with your key.",
  },
  {
    property: "Where it lives",
    key: "On your computer, your server or your CI secrets. Never in firmware, an app, a browser or a repository.",
    tokens: "On the one device it was created for, such as the directory the virtual lamp runs in. An ESP32 board gets its tokens from the Impo app instead.",
  },
  {
    property: "Bound to",
    key: "Your developer account.",
    tokens: "Your account and one pairing, that is one device. Not to a product and not to the hardware: the device declares product_id each time it connects, and it reads that product's dev manifest only if the product is yours.",
  },
  {
    property: "Can",
    key: "Pair devices to your account; create and rename products; save, preview and publish manifests; register and revoke official units.",
    tokens: "Connect that one device to your account through the gadget gateway.",
  },
  {
    property: "Cannot",
    key: "Create or revoke keys, change your profile, create batches, or sign in to Impo.",
    tokens: "Edit manifests, pair other devices, or call the developer API.",
  },
  {
    property: "Expires",
    key: "Never; it works until you revoke it.",
    tokens: "access_token after 4 hours (the SDK renews it with the refresh_token); refresh_token after 365 days.",
  },
  {
    property: "To stop it",
    key: "Revoke it on the API keys page. Devices it already paired keep working; remove them separately.",
    tokens: "Remove the device from your account in Gadgets in the Impo app or on the web. Pair it again to get new tokens.",
  },
];

/** API key versus a device's tokens; shown in the quickstart and the API reference. */
function Credentials() {
  return (
    <Table<(typeof credentials)[number]>
      data={credentials}
      density="compact"
      columns={[
        { key: "property", header: "", width: proportional(0.8) },
        { key: "key", header: "API key", width: proportional(2) },
        { key: "tokens", header: "Device tokens (pairing.json)", width: proportional(2) },
      ]}
    />
  );
}

export function Home() {
  return (
    <Page
      eyebrow="Impo Developers"
      title="Build around you."
      description="Connect your gadgets and software to Impo. agent around you"
    >
      <HStack gap={3} style={{ flexWrap: "wrap" }}>
        <Button
          label="Create a product"
          variant="primary"
          href="/developers/products/new"
        />
        <Button label="Read the quickstart" href="/developers/docs" />
      </HStack>
      <CodeBlock
        title="One protocol. Your capabilities."
        language="python"
        width="100%"
        code={`# Describe what your gadget can do.
commands = {
    "lamp.set": {
        "description": "Turn the studio lamp on or off.",
        "required": {"on": {"type": "boolean"}},
    }
}

# Your gadget implements the command.
def run_command(command, params, timeout_ms):
    return {"ok": True, "payload": {"on": params["on"]}}`}
      />
      <Divider />
      <VStack gap={4}>
        <Heading level={2}>From an idea to a connected gadget</Heading>
        <Grid columns={{ minWidth: 220 }} gap={4}>
          {[
            [
              "01",
              "Create a key and a product",
              "Sign in with your Impo account, complete a short developer profile, generate an API key and create a product for your kind of gadget.",
            ],
            [
              "02",
              "Describe it and try it",
              "Write the manifest: what the gadget is, its commands and events. Connect a development board or the virtual lamp; it joins your account and reads the dev manifest.",
            ],
            [
              "03",
              "Ship it",
              "Publish the manifest to production and make a batch. Each unit carries an eFuse key, and its user sets it up in the Impo app.",
            ],
          ].map(([step, label, description]) => (
            <Card key={step}>
              <VStack gap={2}>
                <Text type="supporting" color="secondary">
                  {step}
                </Text>
                <Text weight="semibold">{label}</Text>
                <Text type="supporting" color="secondary">
                  {description}
                </Text>
              </VStack>
            </Card>
          ))}
        </Grid>
      </VStack>
      <Card>
        <VStack gap={4}>
          <Heading level={2}>Build with your coding agent</Heading>
          <Text color="secondary">
            The Impo developer skill lets Claude Code and other agents that read
            SKILL.md do the whole workflow with your API key: create products,
            write and preview manifests, build and flash a development board or
            run the virtual lamp, and publish for a firmware version, right next
            to your firmware.
          </Text>
          <HStack gap={3} style={{ flexWrap: "wrap" }}>
            <Button label="↗ impoai/impo-developer-skills" href={skillRepo} />
            <Button
              label="How to install it"
              href="/developers/docs#skill"
              variant="ghost"
            />
          </HStack>
        </VStack>
      </Card>
      <Card variant="muted">
        <VStack gap={4}>
          <Heading level={2}>Hardware optional. Possibilities open.</Heading>
          <Text color="secondary">
            Start with the virtual lamp on your laptop. Move to a real gadget
            when you are ready; the protocol does not change.
          </Text>
          <HStack gap={3} style={{ flexWrap: "wrap" }}>
            <Button
              label="↗ Explore the Gadget SDK"
              href="https://github.com/impoai/impo-gadget-sdk"
            />
            <Button
              label="API reference"
              href="/developers/docs/api"
              variant="ghost"
            />
          </HStack>
        </VStack>
      </Card>
    </Page>
  );
}

export function Quickstart() {
  return (
    <Page
      title="Connect your first gadget"
      description="Your coding agent does every step with the Impo developer skill. Each step shows what to ask and the commands it runs, so you can also run them yourself."
      outline={[
        { id: "skill", label: "1. Get a key and the skill", level: 2 },
        { id: "credentials", label: "API key and device tokens", level: 2 },
        { id: "product", label: "2. Create a product", level: 2 },
        { id: "manifest", label: "3. Write the manifest", level: 2 },
        { id: "device", label: "4. Connect a development device", level: 2 },
        { id: "publish", label: "5. Publish to production", level: 2 },
        { id: "batches", label: "6. Manufacture with batches", level: 2 },
      ]}
    >
      <VStack gap={4}>
        <Heading id="skill" level={2}>
          1. Get a key and the skill
        </Heading>
        <Text>
          Sign in with your Impo account, complete your developer profile, open
          API keys and generate a key. It is shown once; keep it in your
          password manager. Then install the Impo developer skill, an
          open-source agent skill with a standard-library Python CLI, and
          export the key in the shell your agent runs in.
        </Text>
        <HStack gap={3} style={{ flexWrap: "wrap" }}>
          <Button label="Open API keys" href="/developers/keys" />
          <Button label="↗ impoai/impo-developer-skills" href={skillRepo} />
        </HStack>
        <CodeBlock code={skillInstall} language="bash" width="100%" isWrapped />
        <Text color="secondary">
          The commands below are the skill’s CLI, run from its directory
          (skills/impo-gadget-developer). Your agent runs them for you; it asks
          before publishing, because publishing changes what customers’ devices
          read.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="credentials" level={2}>
          API key and device tokens
        </Heading>
        <Text>
          There are two credentials, and the API key never goes on a device.
          Your API key stays with you. A device gets its own tokens: an ESP32
          board from the Impo app when you set it up, and a program on a
          computer from pair, which uses your key once and writes pairing.json
          for that one device. Never put your API key in firmware, in an app or
          on a device you give to someone: anyone who reads it could pair
          devices to your account and change your manifests.
        </Text>
        <Credentials />
        <Text color="secondary">
          Official units use neither: they carry an eFuse key from a batch, and
          the Impo app gives them tokens for their owner's account when the
          owner sets them up.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="product" level={2}>
          2. Create a product
        </Heading>
        <AgentStep
          prompt="Create an Impo product called Studio Lamp."
          commands={`python3 scripts/impo.py product create "Studio Lamp"
# Created 'Studio Lamp'. Product ID: ${productExample}`}
        />
        <Text>
          Impo assigns the product ID, a UUID. It identifies the product and
          never changes: firmware declares it as product_id, and manifests and
          batches refer to it. The name is only a label; you can rename the
          product, and names do not need to be unique. You can also create
          products in the portal.
        </Text>
        <HStack gap={3}>
          <Button label="Open products" href="/developers/products" />
        </HStack>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="manifest" level={2}>
          3. Write the manifest
        </Heading>
        <Text>
          A manifest tells the agent what your gadget is: a system prompt, scenarios, the
          commands the firmware registers with their parameter schemas, and the
          events it sends. Keep it in a file next to your firmware. Pushing it
          saves the product’s next dev revision; you can also fill in the Edit
          manifest tab in the portal.
        </Text>
        <AgentStep
          prompt="Write the Studio Lamp manifest from this firmware's commands, preview it and push it."
          commands={`python3 scripts/impo.py manifest preview studio-lamp.manifest.json
python3 scripts/impo.py manifest push studio-lamp.manifest.json`}
        />
        <CodeBlock
          title="studio-lamp.manifest.json"
          code={manifestFile}
          language="json"
          width="100%"
        />
        <Text color="secondary">
          "product" is the product ID; it tells the CLI where the file belongs
          and is not part of the manifest. The full field reference is in the
          skill’s <a href={`${skillFiles}/reference/manifest.md`}>reference/manifest.md</a>.
        </Text>
        <FirmwareExample />
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="device" level={2}>
          4. Connect a development device
        </Heading>
        <Text>
          A development device joins your own account and reads the product’s
          dev manifest. Use a board with the Impo Gadget SDK firmware, or the
          virtual lamp if you have no hardware.
        </Text>
        <Heading level={3}>An ESP32 board</Heading>
        <AgentStep
          prompt="Build the Gadget SDK firmware for my board with my Studio Lamp product ID and flash it."
          commands={`cd impo-gadget-sdk/esp32
tools/board.sh <board> build
sed -i.bak 's/^CONFIG_GADGET_PRODUCT_ID=.*/CONFIG_GADGET_PRODUCT_ID="${productExample}"/' build-<board>/sdkconfig
tools/board.sh <board> build
tools/board.sh <board> flash <port>`}
        />
        <Text>
          Then set the board up in the Impo app on your own account, as the SDK
          README describes. That step needs your phone. The app gives the board
          its tokens, so the board holds no API key and no pairing.json. Once
          connected, it declares your product ID and shows in Gadgets as Studio
          Lamp · Custom.
        </Text>
        <Heading level={3}>The virtual lamp, no hardware</Heading>
        <AgentStep
          prompt="Try my Studio Lamp product with the virtual lamp."
          commands={`git clone https://github.com/impoai/impo-gadget-sdk
python3 -m venv .venv && . .venv/bin/activate
pip install -e impo-gadget-sdk/linux
python3 scripts/impo.py pair "Studio lamp" -o pairing.json
python3 examples/virtual_lamp.py --pairing pairing.json --product ${productExample}`}
        />
        <Text>
          pair runs on your computer. It uses your key once to create the
          lamp’s own tokens and saves them in pairing.json with owner-only
          permissions; the key itself is never saved. The lamp connects with
          those tokens and declares your product ID. When it prints Registered,
          open Gadgets in the Impo app, select Studio lamp and ask the agent to
          turn it on. Push a changed manifest and the lamp receives the new
          revision without reconnecting.
        </Text>
        <Button
          label="↗ Read the SDK documentation"
          href="https://github.com/impoai/impo-gadget-sdk"
          variant="ghost"
        />
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="publish" level={2}>
          5. Publish to production
        </Heading>
        <AgentStep
          prompt="Publish the Studio Lamp manifest for firmware 0 to production."
          commands={`python3 scripts/impo.py manifest publish ${productExample} --min-firmware 0`}
        />
        <Text>
          Publishing copies the dev manifest for that minimum firmware to
          production; the Manifest tab has the same button. Official units in
          production read it now if connected, or on their next connection.
          Development devices keep reading dev, so you can try the next revision
          first.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="batches" level={2}>
          6. Manufacture with batches
        </Heading>
        <List hasDividers>
          <ListItem
            label="Create a batch"
            description="On the product’s Batches & units tab, signed in. The batch key is shown once; load it into your factory provisioning, which derives each unit’s eFuse key from it."
          />
          <ListItem
            label="Register each unit"
            description="Its ID is the chip’s factory MAC. Register units in the portal, or have your agent run impo.py unit register from the factory line."
          />
          <ListItem
            label="Its user sets it up"
            description="In the Impo app over Bluetooth, on their own account. The unit proves its identity on every connection and reads the manifest of its batch’s environment."
          />
          <ListItem
            label="No API key in any firmware"
            description="Official units need no key: the eFuse key proves the unit, and the Impo app gives it tokens for its owner's account."
          />
        </List>
      </VStack>
    </Page>
  );
}

const access: { route: string; key: string; session: string }[] = [
  { route: "POST /pairings", key: "Yes", session: "—" },
  { route: "GET, POST /gadget-products", key: "Yes", session: "Yes" },
  { route: "GET, PATCH /gadget-products/:id", key: "Yes", session: "Yes" },
  {
    route: "POST /gadget-products/:id/manifests/preview",
    key: "Yes",
    session: "Yes",
  },
  {
    route: "PUT /gadget-products/:id/manifests/dev",
    key: "Yes",
    session: "Yes",
  },
  {
    route: "POST /gadget-products/:id/manifests/publish",
    key: "Yes",
    session: "Yes",
  },
  {
    route: "POST /gadget-products/:id/units, /units/:unitId/revoke",
    key: "Yes",
    session: "Yes",
  },
  { route: "POST /gadget-products/:id/batches", key: "—", session: "Yes" },
  { route: "GET, POST /keys · DELETE /keys/:id", key: "—", session: "Yes" },
  { route: "GET, PUT /profile", key: "—", session: "Yes" },
];
const errors: { status: string; meaning: string; action: string }[] = [
  {
    status: "400",
    meaning: "Invalid request",
    action: "Check field names and values; the message names the field.",
  },
  {
    status: "401",
    meaning: "Invalid API key",
    action: "The key is unknown or revoked. Do not retry with it.",
  },
  {
    status: "403",
    meaning: "Not allowed",
    action:
      "Complete your developer profile, or sign in to the portal for batches and keys.",
  },
  {
    status: "404",
    meaning: "Not found",
    action: "The product does not exist or belongs to another account.",
  },
  {
    status: "409",
    meaning: "Conflict",
    action: "The batch ID is taken. Batch IDs are unique across Impo.",
  },
  {
    status: "410",
    meaning: "Device removed",
    action:
      "This pairing was removed from its account. Pair again with a new request ID.",
  },
  {
    status: "503",
    meaning: "Temporarily unavailable",
    action: "Retry the same request after a delay.",
  },
];

export function APIReference() {
  return (
    <Page
      title="Developer API"
      description="Pair development devices and manage products with your API key. The portal uses the same routes with your Impo session."
      outline={[
        { id: "base", label: "API base URL", level: 2 },
        { id: "auth", label: "Authentication", level: 2 },
        { id: "pair", label: "Pair a development device", level: 2 },
        { id: "manifests", label: "Products and manifests", level: 2 },
        { id: "errors", label: "Handle errors", level: 2 },
      ]}
    >
      <CodeBlock
        id="base"
        title="API base URL"
        code="https://impo.ai/api/v1/developers"
        language="text"
        width="100%"
      />
      <VStack gap={4}>
        <Heading id="auth" level={2}>
          Authentication
        </Heading>
        <Text>
          Send your API key as a bearer token: Authorization: Bearer impo_dev_….
          Keys belong to your account; generate and revoke them on the API keys
          page. Call the API from your computer, server or CI, never from
          firmware or a browser. Bodies are JSON, unsupported fields are
          rejected, and errors use
          {" {error: {code, message, retryable}}"}.
        </Text>
        <Credentials />
        <Text color="secondary">
          Using a coding agent? The{" "}
          <a href={skillRepo}>Impo developer skill</a> calls these routes for
          you; see <a href="/developers/docs#skill">Use a coding agent</a>.
        </Text>
        <Table<(typeof access)[number]>
          data={access}
          density="compact"
          columns={[
            {
              key: "route",
              header: "Route",
              width: proportional(4),
              renderCell: (row) => <Code>{row.route}</Code>,
            },
            { key: "key", header: "With an API key", width: proportional(1) },
            { key: "session", header: "Signed in", width: proportional(1) },
          ]}
        />
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="pair" level={2}>
          Pair a development device
        </Heading>
        <Text>
          POST /pairings · API key only. For a program on a computer, such as
          the virtual lamp; an ESP32 board gets its tokens from the Impo app.
          Generate one UUID per device. The device joins the key owner’s account
          and reads the dev manifest of the product it declares. Retrying with the same request ID returns the
          same pairing; it never creates a second device.
        </Text>
        <Grid columns={{ minWidth: 320 }} gap={3}>
          <CodeBlock
            title="Request"
            code={String.raw`curl https://impo.ai/api/v1/developers/pairings \
  -H "Authorization: Bearer $IMPO_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"requestId":"REPLACE_WITH_UUID","name":"Studio lamp"}'`}
            language="bash"
            width="100%"
            isWrapped
          />
          <CodeBlock
            title="201 · Response"
            language="json"
            width="100%"
            code={JSON.stringify(
              {
                pairing: {
                  access_token: "…",
                  refresh_token: "…",
                  token_type: "device",
                  api_url_v2: "https://gadgets.impo.ai",
                  noise_host: "gadgets.impo.ai",
                  access_token_saved_at: 1792094400,
                },
              },
              null,
              2,
            )}
          />
        </Grid>
        <Text>
          Save pairing as the SDK’s pairing.json, readable only by the device’s
          user. Its tokens refresh through the gateway and outlive the key; to
          remove the device, remove it from Gadgets in the Impo app. A removed
          device answers 410 until you pair it again with a new request ID.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="manifests" level={2}>
          Products and manifests
        </Heading>
        <Text>
          PUT /gadget-products/:id/manifests/dev saves the body as the next dev
          revision for its minimum firmware. POST …/manifests/publish copies a
          dev manifest to production. Both return the saved manifest and how
          many accounts were updated.
        </Text>
        <Text>
          Keep the gadget's identity and general rules in systemPrompt. Define
          goal-specific behavior separately in scenarios: each has a name, when
          it applies, and instructions for using capabilities, stopping and
          delivering the result. The agent reads these as a distinct section of
          the derived instructions. Scenarios do not add commands or
          permissions. Omitting scenarios preserves them on an existing dev
          manifest; send an empty array to clear them.
        </Text>
        <CodeBlock
          language="bash"
          width="100%"
          isWrapped
          code={String.raw`curl -X PUT https://impo.ai/api/v1/developers/gadget-products/$PRODUCT_ID/manifests/dev \
  -H "Authorization: Bearer $IMPO_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"minFirmware":"0","systemPrompt":"…","commands":[…],"events":[],"scenarios":[]}'

curl https://impo.ai/api/v1/developers/gadget-products/$PRODUCT_ID/manifests/publish \
  -H "Authorization: Bearer $IMPO_API_KEY" \
  -H 'Content-Type: application/json' -d '{"minFirmware":"0"}'`}
        />
        <FirmwareExample />
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="errors" level={2}>
          Handle errors
        </Heading>
        <Table<(typeof errors)[number]>
          data={errors}
          density="compact"
          columns={[
            {
              key: "status",
              header: "Status",
              width: proportional(1),
              renderCell: (row) => <Code>{row.status}</Code>,
            },
            { key: "meaning", header: "Meaning", width: proportional(2) },
            { key: "action", header: "What to do", width: proportional(4) },
          ]}
        />
      </VStack>
    </Page>
  );
}
