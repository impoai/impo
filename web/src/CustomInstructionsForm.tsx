import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { TextArea } from "@astryxdesign/core/TextArea";
import { Button, ErrorNotice, HStack, VStack } from "./ui";
import { useSession } from "./session";
import type { Profile } from "./api/types";

/** Account response preferences, shared by the Web and Desktop settings routes. */
export function CustomInstructionsForm({ profile }: { profile?: Profile }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [draft, setDraft] = useState(profile?.customInstructions ?? "");
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  useEffect(() => {
    if (!dirty) setDraft(profile?.customInstructions ?? "");
  }, [profile?.customInstructions, dirty]);
  const value = draft.trim();
  const valid = value.length <= 4000 && !value.includes("\0");
  function edit(value: string) {
    setDraft(value);
    setDirty(true);
    setSaved(false);
    setError(undefined);
  }
  async function save() {
    setBusy(true);
    setError(undefined);
    setSaved(false);
    try {
      await cache.cancelQueries({ queryKey: ["/profile"] });
      const result = await api.mutate<Profile>(
        "/profile",
        { customInstructions: value },
        "PATCH",
      );
      if (!mounted.current) return;
      if (result.customInstructions !== value)
        throw new Error("Your instructions were not saved. Please try again.");
      await cache.cancelQueries({ queryKey: ["/profile"] });
      if (!mounted.current) return;
      cache.setQueryData(["/profile"], result);
      setDraft(value);
      setDirty(false);
      setSaved(true);
    } catch (error) {
      if (mounted.current) setError(error);
    } finally {
      if (mounted.current) setBusy(false);
    }
  }
  if (profile?.customInstructions === undefined) {
    return <p>Custom instructions are not available on this server yet.</p>;
  }
  return (
    <VStack gap={4}>
      <p className="lede">
        Tell your agent how you like responses to be written. These preferences
        sync across your devices and apply to new replies, Moments and Rewind
        summaries.
      </p>
      <TextArea
        label="Custom instructions"
        isOptional
        value={draft}
        onChange={edit}
        rows={8}
        width="100%"
        isDisabled={busy}
        placeholder="Lead with the conclusion. Distinguish facts from assumptions. State uncertainty clearly."
        status={
          !valid
            ? {
                type: "error",
                message:
                  "Use at most 4,000 characters and remove null characters.",
              }
            : undefined
        }
      />
      <p className="muted">
        {value.length.toLocaleString()} / 4,000 characters
      </p>
      <p className="muted">
        Your current request takes priority. Changes apply when the next reply
        starts. Clear the text and save to use the default style.
      </p>
      {error != null && <ErrorNotice error={error} />}
      <HStack gap={3}>
        <Button
          label={busy ? "Saving…" : "Save"}
          isDisabled={busy || !valid || !dirty}
          onClick={() => void save()}
        />
        <Button
          label="Clear"
          variant="secondary"
          isDisabled={busy || !draft}
          onClick={() => edit("")}
        />
      </HStack>
      {saved && <p role="status">Saved</p>}
    </VStack>
  );
}
