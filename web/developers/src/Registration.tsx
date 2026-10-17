import { useState, type ReactNode } from "react";
import { VStack, HStack } from "@astryxdesign/core/Stack";
import { Text } from "@astryxdesign/core/Text";
import { TextInput } from "@astryxdesign/core/TextInput";
import { TextArea } from "@astryxdesign/core/TextArea";
import {
  SegmentedControl,
  SegmentedControlItem,
} from "@astryxdesign/core/SegmentedControl";
import { Button } from "@astryxdesign/core/Button";
import { Card } from "@astryxdesign/core/Card";
import { Grid } from "@astryxdesign/core/Grid";
import type { DeveloperProfile, RequestAPI } from "./api";
import {
  ErrorMessage,
  Page,
  ResourceState,
  useAction,
  useResource,
} from "./ui";

export function DeveloperGate({
  api,
  email,
  children,
  edit = false,
}: {
  api: RequestAPI;
  email: string;
  children?: ReactNode;
  edit?: boolean;
}) {
  const resource = useResource<{ profile: DeveloperProfile | null }>(
    api,
    "/profile",
  );
  if (!resource.data)
    return (
      <Page title="Developer profile">
        <ResourceState {...resource} />
      </Page>
    );
  if (!resource.data.profile || edit)
    return (
      <Registration
        api={api}
        initial={resource.data.profile}
        email={email}
        done={resource.reload}
      />
    );
  return children;
}
function Registration({
  api,
  initial,
  email,
  done,
}: {
  api: RequestAPI;
  initial: DeveloperProfile | null;
  email: string;
  done: () => void;
}) {
  const [kind, setKind] = useState<"individual" | "company">(
    initial?.kind || "individual",
  );
  const [name, setName] = useState(initial?.name || "");
  const [contactEmail, setEmail] = useState(
    initial?.contactEmail || (email.includes("@") ? email : ""),
  );
  const [website, setWebsite] = useState(initial?.website || "");
  const [purpose, setPurpose] = useState(initial?.purpose || "");
  const [saved, setSaved] = useState(false);
  const action = useAction();
  const [attempted, setAttempted] = useState(false);
  const errors = {
    name: !name.trim()
      ? "Enter a name."
      : name.length > 120
        ? "At most 120 characters."
        : undefined,
    contactEmail:
      !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(contactEmail.trim()) ||
      contactEmail.length > 254
        ? "Enter a valid email address."
        : undefined,
    website: website.length > 500 ? "At most 500 characters." : undefined,
    purpose: !purpose.trim()
      ? "Describe what you plan to build."
      : purpose.length > 1000
        ? "At most 1,000 characters."
        : undefined,
  };
  const valid = !Object.values(errors).some(Boolean);
  // A field shows its error after the first submit attempt.
  const status = (message?: string) =>
    attempted && message ? { type: "error" as const, message } : undefined;
  return (
    <Page
      title={initial ? "Developer profile" : "Become an Impo developer"}
      description="Use your existing Impo account. Tell us a little about yourself or your company to start building."
    >
      <Card>
        <VStack gap={4}>
          <SegmentedControl
            label="Developer type"
            value={kind}
            onChange={(value) => setKind(value as typeof kind)}
          >
            <SegmentedControlItem value="individual" label="Individual" />
            <SegmentedControlItem value="company" label="Company" />
          </SegmentedControl>
          <Grid columns={{ minWidth: 240 }} gap={4}>
            <TextInput
              label={kind === "company" ? "Company name" : "Full name"}
              value={name}
              onChange={setName}
              isRequired
              status={status(errors.name)}
              autoComplete={kind === "company" ? "organization" : "name"}
            />
            <TextInput
              label="Contact email"
              type="email"
              value={contactEmail}
              onChange={setEmail}
              isRequired
              status={status(errors.contactEmail)}
              autoComplete="email"
            />
          </Grid>
          <TextInput
            label="Website"
            description="Optional."
            value={website}
            onChange={setWebsite}
            status={status(errors.website)}
            placeholder="https://example.com"
            autoComplete="url"
          />
          <TextArea
            label="What are you planning to build?"
            value={purpose}
            onChange={setPurpose}
            isRequired
            status={status(errors.purpose)}
            maxLength={1000}
            placeholder="A short description of your gadget or application."
          />
          {attempted && !valid && (
            <Text role="alert" weight="semibold">
              Fix the highlighted fields to continue.
            </Text>
          )}
          <ErrorMessage error={action.error} />
          {saved && <Text role="status">Your developer profile is saved.</Text>}
          <HStack gap={3} vAlign="center" style={{ flexWrap: "wrap" }}>
            <Button
              label={initial ? "Save profile" : "Register as a developer"}
              variant="primary"
              isLoading={action.busy}
              onClick={() => {
                setAttempted(true);
                if (!valid) return;
                void action.run(
                  () =>
                    api("/profile", "PUT", {
                      kind,
                      name,
                      contactEmail,
                      website,
                      purpose,
                    }),
                  () => {
                    setSaved(true);
                    done();
                  },
                );
              }}
            />
            <Text type="supporting" color="secondary">
              {initial
                ? "Changes apply immediately."
                : "Registration takes effect immediately."}
            </Text>
          </HStack>
        </VStack>
      </Card>
    </Page>
  );
}
