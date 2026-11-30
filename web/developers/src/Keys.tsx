import { useState, type CSSProperties } from "react";
import { VStack, HStack, StackItem } from "@astryxdesign/core/Stack";
import { Text, Heading } from "@astryxdesign/core/Text";
import { Button } from "@astryxdesign/core/Button";
import { TextInput } from "@astryxdesign/core/TextInput";
import { List } from "@astryxdesign/core/List";
import { Card } from "@astryxdesign/core/Card";
import { Token } from "@astryxdesign/core/Token";
import { Grid } from "@astryxdesign/core/Grid";
import type { DeveloperKey, RequestAPI } from "./api";
import {
  ConfirmButton,
  DetailRow,
  dateLabel,
  ErrorMessage,
  Page,
  ResourceState,
  useAction,
  useResource,
} from "./ui";

const mono = {
  "--font-family-body": "var(--font-family-code)",
} as CSSProperties;

/** Account-level keys: pair development devices and manage products from scripts. */
export function Keys({ api }: { api: RequestAPI }) {
  const resource = useResource<{ keys: DeveloperKey[] }>(api, "/keys");
  const [name, setName] = useState("");
  const [created, setCreated] = useState<{
    name: string;
    token: string;
  } | null>(null);
  const action = useAction();
  const generate = () =>
    void action.run(
      () =>
        api<DeveloperKey & { token: string }>("/keys", "POST", {
          name: name.trim(),
        }),
      (key) => {
        setCreated({ name: key.name, token: key.token });
        setName("");
        resource.reload();
      },
    );
  return (
    <Page
      title="API keys"
      description="Keys for your account. A key pairs your development devices with your account and manages your products from scripts and CI."
    >
      {created && (
        <Card>
          <VStack gap={3}>
            <Heading level={2}>Save your API key</Heading>
            <Text color="secondary">
              This key for {created.name} is shown once. Impo cannot show it
              again. Store it somewhere safe, such as a password manager or your
              CI secrets.
            </Text>
            <HStack gap={2} vAlign="end" style={{ flexWrap: "wrap" }}>
              <StackItem size="fill">
                <TextInput
                  label="New API key"
                  value={created.token}
                  isReadOnly
                  style={mono}
                />
              </StackItem>
              <Button
                label="Copy key"
                clickAction={async () => {
                  await navigator.clipboard.writeText(created.token);
                }}
              />
              <Button
                label="I saved it"
                variant="primary"
                onClick={() => setCreated(null)}
              />
            </HStack>
          </VStack>
        </Card>
      )}
      <VStack gap={3}>
        <HStack gap={2} vAlign="end" style={{ flexWrap: "wrap" }}>
          <StackItem size="fill">
            <TextInput
              label="Key name"
              description="Where you will use it, so you can recognize it later."
              value={name}
              onChange={setName}
              placeholder="e.g. Laptop or CI"
              onEnter={() => {
                if (name.trim() && name.length <= 80 && !created) generate();
              }}
            />
          </StackItem>
          <Button
            label="Generate key"
            variant="primary"
            isLoading={action.busy}
            isDisabled={!name.trim() || name.length > 80 || !!created}
            onClick={generate}
          />
        </HStack>
        <ErrorMessage error={action.error} />
      </VStack>
      <ResourceState {...resource} />
      {resource.data &&
        (resource.data.keys.length ? (
          <Card padding={0}>
            <List hasDividers>
              {resource.data.keys.map((key) => (
                <DetailRow
                  key={key.id}
                  label={key.name}
                  description={`${key.prefix}… · Created ${dateLabel(key.createdAt)} · ${key.revokedAt ? `Revoked ${dateLabel(key.revokedAt)}` : `Last used ${key.lastUsedAt ? dateLabel(key.lastUsedAt) : "never"}`}`}
                  endContent={
                    key.revokedAt ? (
                      <Token label="Revoked" />
                    ) : (
                      <ConfirmButton
                        label="Revoke key"
                        title={`Revoke ${key.name}?`}
                        description="Scripts using this key stop working and devices can no longer pair with it. Devices already paired stay on your account; remove them in the Impo app."
                        action={() => api(`/keys/${key.id}`, "DELETE")}
                        done={resource.reload}
                      />
                    )
                  }
                />
              ))}
            </List>
          </Card>
        ) : (
          <Text color="secondary">
            No keys yet. Generate one for the Impo developer skill.
          </Text>
        ))}
      <Grid columns={{ minWidth: 280 }} gap={4}>
        <Card>
          <VStack gap={2}>
            <Text weight="semibold">A key can</Text>
            <Text type="supporting" color="secondary">
              Create products, save and publish manifests, and register or
              revoke official units. Create tokens (pair) for a development
              program on a computer, such as the virtual lamp, so it can join
              your account. An ESP32 board needs no key: it gets its tokens
              from the Impo app.
            </Text>
          </VStack>
        </Card>
        <Card>
          <VStack gap={2}>
            <Text weight="semibold">A key cannot</Text>
            <Text type="supporting" color="secondary">
              Create or revoke keys, change your profile, or create batches,
              which reveal a batch key. It never signs in to your Impo account.
              Keep keys on your computer, server or CI. Never put one in
              firmware, an app or a browser: a device gets its own tokens. Revoke a key that may have leaked.{" "}
              <a href="/developers/docs#credentials">API key and device tokens</a>
            </Text>
          </VStack>
        </Card>
      </Grid>
    </Page>
  );
}
