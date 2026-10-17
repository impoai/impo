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
import { Page } from "./ui";

const download = "/developers/examples/";
const install = `git clone https://github.com/impoai/impo-gadget-sdk.git
cd impo-gadget-sdk/linux
python3 -m venv .venv
source .venv/bin/activate
pip install -e .

# Download the setup helper and virtual lamp from this page.
python3 impo_connect.py --name "Studio lamp"
# Paste your gadget’s API key when prompted.
# Open the displayed link and approve the connection.

python3 virtual_lamp.py`;
export function Home() {
  return (
    <Page
      eyebrow="Impo Developers"
      title="Build around you."
      description="Connect your gadgets and software to Impo. A proactive agent, always around you."
    >
      <HStack gap={3} style={{ flexWrap: "wrap" }}>
        <Button
          label="Create a gadget"
          variant="primary"
          href="/developers/gadgets/new"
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
              "Create your gadget",
              "Sign in with your Impo account, complete a short developer profile, then create a gadget and describe it in its manifest.",
            ],
            [
              "02",
              "Connect it",
              "In the Impo app over Bluetooth. Without the app, your gadget shows a connection code and its user approves it on the web.",
            ],
            [
              "03",
              "Give it capabilities",
              "Register commands with the Gadget SDK. Send messages and events to the agent, then handle commands on your device.",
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
      description="Run a virtual lamp on your laptop, then give your agent a command it can use. No hardware required."
      outline={[
        { id: "gadget", label: "1. Create a gadget and key", level: 2 },
        { id: "install", label: "2. Install the SDK and connect", level: 2 },
        { id: "build", label: "3. Make it yours", level: 2 },
        { id: "production", label: "4. Prepare for production", level: 2 },
      ]}
    >
      <VStack gap={4}>
        <Heading id="gadget" level={2}>
          1. Create a gadget and key
        </Heading>
        <Text>
          Open Gadgets, create a gadget, then generate an API key in its Keys
          &amp; connections tab. The virtual lamp has no Bluetooth setup, so it
          connects with a code. The key is shown once.
        </Text>
        <HStack>
          <Button label="Open your gadgets" href="/developers/gadgets" />
        </HStack>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="install" level={2}>
          2. Install the SDK and connect
        </Heading>
        <Text>
          Use Python 3.11 or later on macOS or Linux. Download both example
          files into the SDK’s linux directory, then run these commands.
        </Text>
        <HStack gap={3} style={{ flexWrap: "wrap" }}>
          <Button
            label="Download setup helper"
            href={`${download}impo_connect.py`}
          />
          <Button
            label="Download virtual lamp"
            href={`${download}virtual_lamp.py`}
          />
          <Button
            label="Example license"
            href={`${download}LICENSE`}
            variant="ghost"
          />
        </HStack>
        <CodeBlock code={install} language="bash" width="100%" isWrapped />
        <Text>
          The setup helper asks for the key without echoing it. It displays a
          link and a code. Open the link, check the gadget and device name, and
          allow the connection. The helper polls every 10 seconds and saves
          device credentials in ~/.local/state/impo-gadget/pairing.json with
          owner-only permissions.
        </Text>
        <Text>
          Keep the virtual lamp running. In your Impo app, open Gadgets, select
          Studio lamp, and ask the agent to turn it on. The example prints the
          command and its result. Open the gadget’s Keys &amp; connections tab
          to inspect its gateway status.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="build" level={2}>
          3. Make it yours
        </Heading>
        <Text>
          Replace the example’s command handler with your device or application
          logic. Describe each command and its parameters so the agent can use
          it. The SDK handles the encrypted persistent connection and command
          responses.
        </Text>
        <CodeBlock
          language="python"
          width="100%"
          code={`# Publish an event from your gadget.
await link.send({
    "method": "link.event",
    "params": {"event": "button_pressed", "data": {"button": "main"}},
})

# Send a message into this gadget's conversation.
await link.send_chat("The studio is ready.")`}
        />
        <Text>
          Messages and events use the connected user’s Impo account. The
          connection receives replies for its own pairing and has no direct
          access to other gadgets or the account API. Your agent processes these
          messages using the account’s enabled tools and context.
        </Text>
        <Button
          label="Read the SDK documentation ↗"
          href="https://github.com/impoai/impo-gadget-sdk"
          variant="ghost"
        />
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="production" level={2}>
          4. Prepare for production
        </Heading>
        <List hasDividers>
          <ListItem
            label="Keep your gadget’s key on your server"
            description="Do not embed a shared API key in browser code or distributed firmware. Your server starts authorization and passes the temporary device code and verification link to that installation over a secure channel."
          />
          <ListItem
            label="Give each installation its own credentials"
            description="Each setup uses a new request ID and user approval. Store pairing credentials securely on the device. A user can revoke their connection at any time."
          />
          <ListItem
            label="Handle reconnection and revocation"
            description="The example refreshes device tokens and reconnects after transport failures. If access is revoked, stop and ask the user to reconnect."
          />
          <ListItem
            label="Rotate keys without interrupting installed devices"
            description="Create a replacement key, update your backend, then revoke the old one. Revocation blocks new and pending authorizations; disconnect a paired installation to revoke its device credentials."
          />
        </List>
        <Text color="secondary">
          The developer portal does not impose gadget approval or enrollment
          quotas. Existing account capabilities and network protections still
          apply. The SDK and these examples have separate licenses from the Impo
          platform.
        </Text>
        <Button label="Read the enrollment API →" href="/developers/docs/api" />
      </VStack>
    </Page>
  );
}

export function APIReference() {
  return (
    <Page
      title="Device authorization API"
      description="For gadgets and software that are not set up in the Impo app. A gadget’s key starts setup, a signed-in user approves it, and the installation receives its own Gadget SDK credentials."
      outline={[
        { id: "base", label: "API base URL", level: 2 },
        { id: "start", label: "Start an authorization", level: 2 },
        { id: "wait", label: "Wait for approval", level: 2 },
        { id: "errors", label: "Handle errors", level: 2 },
        { id: "access", label: "Manage access", level: 2 },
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
        <Heading id="start" level={2}>
          Start an authorization
        </Heading>
        <Text>
          POST /device-authorizations · Authenticate with your gadget’s API key.
          Generate one UUID per installation attempt. Retrying the same request
          ID and name returns the same codes and expiry.
        </Text>
        <Grid columns={{ minWidth: 320 }} gap={3}>
          <CodeBlock
            title="Request"
            code={String.raw`curl https://impo.ai/api/v1/developers/device-authorizations \
  -H "Authorization: Bearer $IMPO_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"requestId":"REPLACE_WITH_UUID","name":"Studio lamp"}'`}
            language="bash"
            width="100%"
            isWrapped
          />
          <CodeBlock
            title="201 · Response"
            code={JSON.stringify(
              {
                deviceCode: "impo_dc_…",
                userCode: "ABCD-1234-EF56",
                verificationURI:
                  "https://impo.ai/developers/connect?code=ABCD-1234-EF56",
                expiresAt: "2026-10-15T20:10:00.000Z",
                interval: 10,
              },
              null,
              2,
            )}
            language="json"
            width="100%"
          />
        </Grid>
        <Text>
          Display the verificationURI and userCode to the user. Codes expire
          after 10 minutes. Treat deviceCode as a secret; never include it or
          the gadget’s key in the browser URL.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="wait" level={2}>
          Wait for approval
        </Heading>
        <Text>
          POST /device-token · Use the temporary device code as the bearer
          token. Send an empty JSON object. Poll no faster than the returned
          interval. HTTP 202 means pending; respect Retry-After.
        </Text>
        <CodeBlock
          language="bash"
          width="100%"
          isWrapped
          code={String.raw`curl https://impo.ai/api/v1/developers/device-token \
  -H "Authorization: Bearer $IMPO_DEVICE_CODE" \
  -H 'Content-Type: application/json' -d '{}'`}
        />
        <CodeBlock
          language="json"
          width="100%"
          code={JSON.stringify(
            {
              status: "paired",
              connectionId: "installation-uuid",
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
        <Text>
          On HTTP 200, save the pairing object as pairing.json for the SDK.
          Repeating the exchange before expiry returns credentials for the same
          installation. It never creates a second pairing. The device code
          expires even after approval; installed credentials continue using the
          gateway’s refresh flow.
        </Text>
      </VStack>
      <Divider />
      <VStack gap={4}>
        <Heading id="errors" level={2}>
          Handle errors
        </Heading>
        <CodeBlock
          language="json"
          width="100%"
          code={JSON.stringify(
            {
              error: {
                code: "authorization_expired",
                message: "This code expired. Start a new connection request.",
                retryable: false,
              },
            },
            null,
            2,
          )}
        />
        <Table<{ status: string; meaning: string; action: string }>
          data={[
            {
              status: "400",
              meaning: "Invalid request",
              action:
                "Check field names, UUID, and nonempty names (80 characters maximum).",
            },
            {
              status: "401",
              meaning: "Invalid credential",
              action:
                "The key or device code is unknown, malformed, or revoked. Stop polling.",
            },
            {
              status: "403",
              meaning: "Authorization declined",
              action:
                "The user declined. Stop polling and do not start another request automatically.",
            },
            {
              status: "409",
              meaning: "Conflicting request",
              action:
                "A request ID was reused with different input. Use a new UUID for a new setup.",
            },
            {
              status: "410",
              meaning: "Expired or revoked",
              action: "Stop polling. Let the user start setup again.",
            },
            {
              status: "503",
              meaning: "Gateway unavailable",
              action:
                "Retry the same request after a delay, within the authorization lifetime.",
            },
          ]}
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
      <Divider />
      <VStack gap={4}>
        <Heading id="access" level={2}>
          Manage access
        </Heading>
        <Text>
          Gadget and connection management use the signed-in console session. A
          gadget’s API keys cannot create gadgets, approve a user’s consent, or
          access the main Impo API. The setup helper demonstrates the complete
          enrollment flow without requiring a browser SDK.
        </Text>
        <Button
          label="Download the setup helper"
          href={`${download}impo_connect.py`}
        />
      </VStack>
    </Page>
  );
}
