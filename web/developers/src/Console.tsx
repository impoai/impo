import { useState, type CSSProperties } from "react";
import { useSearchParams } from "react-router";
import { VStack, HStack } from "@astryxdesign/core/Stack";
import { Text, Heading } from "@astryxdesign/core/Text";
import { Button } from "@astryxdesign/core/Button";
import { TextInput } from "@astryxdesign/core/TextInput";
import { List } from "@astryxdesign/core/List";
import { Card } from "@astryxdesign/core/Card";
import { Code } from "@astryxdesign/core/Code";
import { Divider } from "@astryxdesign/core/Divider";
import type { Connection, Consent, RequestAPI } from "./api";
import {
  ConfirmButton,
  DetailRow,
  ConnectionStatus,
  ErrorMessage,
  Page,
  ResourceState,
  useAction,
  useResource,
} from "./ui";

export function Connections({ api }: { api: RequestAPI }) {
  const resource = useResource<{ connections: Connection[] }>(
    api,
    "/connections",
  );
  return (
    <Page
      title="Your connections"
      description="Gadgets and software you have authorized to connect to your Impo account."
    >
      <ResourceState {...resource} />
      {resource.data &&
        (resource.data.connections.length ? (
          <Card padding={0}>
            <List hasDividers>
              {resource.data.connections.map((connection) => (
                <DetailRow
                  key={connection.id}
                  label={connection.name}
                  description={connection.gadgetName}
                  endContent={
                    <HStack gap={2} vAlign="center">
                      <ConnectionStatus connection={connection} />
                      {connection.decision === "approved" && (
                        <ConfirmButton
                          label="Disconnect"
                          title={`Disconnect ${connection.name}?`}
                          description="The device will need your approval to connect again. Its conversation history stays in your account."
                          action={() =>
                            api(`/connections/${connection.id}`, "DELETE")
                          }
                          done={resource.reload}
                        />
                      )}
                    </HStack>
                  }
                />
              ))}
            </List>
          </Card>
        ) : (
          <Card variant="muted">
            <VStack gap={3}>
              <Heading level={2}>No connections yet.</Heading>
              <Text color="secondary">
                When you approve a gadget or application, it appears here. You
                can disconnect it at any time.
              </Text>
            </VStack>
          </Card>
        ))}
    </Page>
  );
}

export function Connect({
  api,
  account,
}: {
  api: RequestAPI;
  account: string;
}) {
  const [params, setParams] = useSearchParams();
  const [code, setCode] = useState(params.get("code") || "");
  const current = params.get("code");
  return (
    <Page
      title="Connect to Impo"
      description={`You are signed in as ${account}.`}
    >
      {current ? (
        <ConsentForm
          key={current}
          api={api}
          code={current}
          reset={() => setParams({})}
        />
      ) : (
        <Card>
          <VStack gap={4}>
            <Text>
              Enter the code shown by the gadget or application you are setting
              up.
            </Text>
            <TextInput
              label="Connection code"
              value={code}
              onChange={setCode}
              placeholder="ABCD-1234-EF56"
              style={
                {
                  "--font-family-body": "var(--font-family-code)",
                } as CSSProperties
              }
            />
            <HStack>
              <Button
                label="Continue"
                variant="primary"
                isDisabled={
                  !/^[A-F0-9]{12}$/i.test(code.replaceAll(/[ -]/g, ""))
                }
                onClick={() =>
                  setParams({ code: code.replaceAll(" ", "").toUpperCase() })
                }
              />
            </HStack>
          </VStack>
        </Card>
      )}
    </Page>
  );
}
function ConsentForm({
  api,
  code,
  reset,
}: {
  api: RequestAPI;
  code: string;
  reset: () => void;
}) {
  const resource = useResource<Consent>(
    api,
    `/connect/${encodeURIComponent(code)}`,
  );
  const action = useAction();
  const [decision, setDecision] = useState<string>();
  const value = decision || resource.data?.decision;
  // The API refuses an expired or revoked code with 410; say so instead of a bare error.
  const closed =
    resource.errorCode === "authorization_expired"
      ? "This request has expired"
      : resource.errorCode === "authorization_revoked"
        ? "This request was revoked"
        : null;
  if (value === "approved" || value === "denied" || closed)
    return (
      <Card variant={value === "approved" ? "muted" : undefined}>
        <VStack gap={4}>
          <Heading level={2}>
            {closed ??
              (value === "approved"
                ? "Connection authorized"
                : "Connection declined")}
          </Heading>
          <Text>
            {closed
              ? resource.errorCode === "authorization_expired"
                ? "Codes are valid for 10 minutes. Start setup again on the device to get a new code."
                : `${resource.error} No access was granted to your account.`
              : value === "approved"
                ? "Return to your device or application to finish setup. You can disconnect it at any time."
                : "No access was granted to your account."}
          </Text>
          <HStack gap={2} style={{ flexWrap: "wrap" }}>
            <Button
              label="View your connections"
              href="/developers/connections"
            />
            {value !== "approved" && (
              <Button
                label="Enter another code"
                variant="ghost"
                onClick={reset}
              />
            )}
          </HStack>
        </VStack>
      </Card>
    );
  return (
    <VStack gap={4}>
      <ResourceState {...resource} />
      {resource.data && (
        <>
          <Heading level={2}>
            Allow {resource.data.gadget.name} to connect?
          </Heading>
          <Text color="secondary">
            {resource.data.gadget.description ||
              "This developer has not added a description."}
          </Text>
          <Card>
            <VStack gap={3}>
              <VStack gap={1}>
                <Text weight="semibold">{resource.data.name}</Text>
                <Text type="supporting" color="secondary">
                  Code: <Code>{code}</Code>
                </Text>
              </VStack>
              <Divider />
              <Text type="supporting">
                This connection can send its own messages and events to your
                Impo agent, receive replies, and make its registered commands
                available to your agent. It has no direct access to the account
                API.
              </Text>
            </VStack>
          </Card>
          <Text type="supporting" color="secondary">
            Approve only if you started this setup and recognize this gadget.
            The developer can see connection diagnostics and can disconnect this
            device. This request expires at{" "}
            {new Date(resource.data.expiresAt).toLocaleTimeString([], {
              hour: "numeric",
              minute: "2-digit",
            })}
            .
          </Text>
          <ErrorMessage error={action.error} />
          <HStack gap={3}>
            {(["approved", "denied"] as const).map((choice) => (
              <Button
                key={choice}
                label={choice === "approved" ? "Allow connection" : "Decline"}
                variant={choice === "approved" ? "primary" : "ghost"}
                isLoading={action.busy}
                onClick={() =>
                  void action.run(
                    () =>
                      api(`/connect/${encodeURIComponent(code)}`, "POST", {
                        decision: choice,
                      }),
                    () => setDecision(choice),
                  )
                }
              />
            ))}
          </HStack>
        </>
      )}
      <HStack>
        <Button label="Enter another code" variant="ghost" onClick={reset} />
      </HStack>
    </VStack>
  );
}
