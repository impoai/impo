import { useState } from "react";
import { useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { TabList, Tab } from "@astryxdesign/core/TabList";
import { Brain, Check, Trash2 } from "lucide-react";
import {
  Button,
  Confirm,
  Empty,
  ErrorNotice,
  Eyebrow,
  HStack,
  Loading,
  TextInput,
  VStack,
} from "./ui";
import { AboutYou as Memories } from "./Library";
import { saveProfile, useApiQuery, useSession } from "./session";
import { personalAgentReference } from "./personal-agent";
import type { Profile, UserModel } from "./api/types";

/** Settings → Memory: the space's overview and stored memories. */
export function MemorySettings() {
  const agent = personalAgentReference();
  const [tab, setTab] = useState("overview");
  return (
    <VStack gap={6}>
      <TabList
        role="tablist"
        aria-label="Memory"
        value={tab}
        onChange={setTab}
        hasDivider
      >
        <Tab
          value="overview"
          label="Overview"
          panelId="memory-overview-panel"
        />
        <Tab value="memories" label="Memories" panelId="memory-facts-panel" />
      </TabList>
      <VStack
        className="memory-panel"
        role="tabpanel"
        id="memory-overview-panel"
        aria-label="Overview"
        hidden={tab !== "overview"}
        gap={0}
      >
        {tab === "overview" && <Overview agent={agent} />}
      </VStack>
      <VStack
        className="memory-panel"
        role="tabpanel"
        id="memory-facts-panel"
        aria-label="Memories"
        hidden={tab !== "memories"}
        gap={0}
      >
        {tab === "memories" && <Memories />}
      </VStack>
    </VStack>
  );
}

/** The agent's reference at the start of a sentence. */
const capital = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);

const day = (value: string) =>
  new Date(value).toLocaleDateString(undefined, {
    month: "short",
    day: "numeric",
  });

/** The user model: what the user is working on, what is still open between them and others, and who matters. */
function Overview({ agent }: { agent: string }) {
  const { api } = useSession();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const model = useApiQuery<UserModel>("/user-model");
  const [error, setError] = useState<unknown>();
  const refresh = () => cache.invalidateQueries({ queryKey: ["/user-model"] });
  async function close(id: string, status: "done" | "dropped") {
    setError(undefined);
    try {
      // A read that started before the write would bring the commitment back.
      await cache.cancelQueries({ queryKey: ["/user-model"] });
      const next = await api.mutate<UserModel>(
        `/user-model/commitments/${id}`,
        { status },
        "PATCH",
      );
      await cache.cancelQueries({ queryKey: ["/user-model"] });
      cache.setQueryData(["/user-model"], next);
    } catch (e) {
      setError(e);
    }
  }
  const forget = (path: string) => async () => {
    await api.mutate(`/user-model/${path}`, {}, "DELETE");
    await refresh();
  };
  if (model.isPending) return <Loading />;
  if (model.error)
    return (
      <ErrorNotice error={model.error} retry={() => void model.refetch()} />
    );
  const { threads, commitments, people } = model.data;
  const open = commitments.filter((c) => c.status === "open");
  const closed = commitments.filter((c) => c.status !== "open");
  const tellMore = (
    <Button
      label={`Tell ${agent} more about you…`}
      icon={<Brain />}
      variant="secondary"
      width="100%"
      className="about-you-compose"
      onClick={() => navigate("/")}
    />
  );
  if (!threads.length && !commitments.length && !people.length)
    return (
      <VStack gap={5}>
        {tellMore}
        <Empty
          title="Nothing here yet."
          body={`As you talk with ${agent} and record Rewinds, what you are working on, what you promised people and who they are appear here.`}
        />
      </VStack>
    );
  return (
    <VStack gap={6}>
      {tellMore}
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2} as="section" aria-labelledby="about-commitments">
        <Eyebrow>
          <span id="about-commitments">Open commitments</span>
        </Eyebrow>
        {!open.length && (
          <p className="muted">
            Nothing open. {capital(agent)} reminds you when something is due.
          </p>
        )}
        {open.map((c) => (
          <VStack key={c.id} className="memory-row" gap={3}>
            <VStack gap={1}>
              <strong>
                {c.direction === "mine"
                  ? `You owe ${c.counterpart ?? "someone"}`
                  : `${c.counterpart ?? "Someone"} owes you`}
              </strong>
              <span>{c.what}</span>
            </VStack>
            <HStack hAlign="between" vAlign="center" gap={3} wrap="wrap">
              <small className="muted">
                {!c.dueAt
                  ? "No due date"
                  : Date.parse(c.dueAt) < Date.now()
                    ? `Overdue since ${day(c.dueAt)}`
                    : `Due ${day(c.dueAt)}`}
              </small>
              <HStack gap={2}>
                <Button
                  label="Done"
                  icon={<Check />}
                  variant="secondary"
                  clickAction={() => close(c.id, "done")}
                />
                <Button
                  label="Won't happen"
                  variant="ghost"
                  clickAction={() => close(c.id, "dropped")}
                />
              </HStack>
            </HStack>
          </VStack>
        ))}
        {closed.map((c) => (
          <HStack
            key={c.id}
            className="memory-row muted"
            hAlign="between"
            vAlign="center"
            gap={3}
          >
            <span>
              <s>{c.what}</s> · {c.status === "done" ? "Done" : "Won't happen"}
              {c.closedAt ? ` ${day(c.closedAt)}` : ""}
            </span>
            <Confirm
              title="Remove this commitment?"
              description={`${capital(agent)} will no longer see it.`}
              label="Remove"
              icon={<Trash2 />}
              action={forget(`commitments/${c.id}`)}
            />
          </HStack>
        ))}
      </VStack>
      <VStack gap={2} as="section" aria-labelledby="about-threads">
        <Eyebrow>
          <span id="about-threads">Working on</span>
        </Eyebrow>
        {!threads.length && <p className="muted">Nothing yet.</p>}
        {threads.map((t) => (
          <VStack key={t.id} className="memory-row" gap={2}>
            <strong>{t.title}</strong>
            {t.summary && <span>{t.summary}</span>}
            <HStack hAlign="between" vAlign="center" gap={3}>
              <small className="muted">
                {t.status === "paused" ? "Paused · " : ""}Last mentioned{" "}
                {day(t.lastActivityAt)}
              </small>
              <Confirm
                title="Remove this?"
                description={`${capital(agent)} will stop treating “${t.title}” as something you are working on.`}
                label="Remove"
                icon={<Trash2 />}
                action={forget(`threads/${t.id}`)}
              />
            </HStack>
          </VStack>
        ))}
      </VStack>
      <VStack gap={2} as="section" aria-labelledby="about-people">
        <Eyebrow>
          <span id="about-people">People</span>
        </Eyebrow>
        {!people.length && <p className="muted">Nobody yet.</p>}
        {people.map((p) => (
          <HStack
            key={p.id}
            className="memory-row"
            hAlign="between"
            vAlign="center"
            gap={3}
          >
            <VStack gap={1}>
              <strong>{p.name}</strong>
              {p.relation && <small className="muted">{p.relation}</small>}
            </VStack>
            <Confirm
              title={`Remove ${p.name}?`}
              description={`${capital(agent)} will forget who ${p.name} is to you.`}
              label="Remove"
              icon={<Trash2 />}
              action={forget(`people/${p.id}`)}
            />
          </HStack>
        ))}
      </VStack>
    </VStack>
  );
}

export function CityForm({
  profile,
  agent,
}: {
  profile: Profile;
  agent: string;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [city, setCity] = useState(profile.location?.city ?? "");
  const [country, setCountry] = useState(profile.location?.country ?? "");
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  async function save(location: Profile["location"] | null) {
    setError(undefined);
    setSaved(false);
    try {
      await saveProfile(api, cache, { location });
      setSaved(true);
    } catch (e) {
      setError(e);
    }
  }
  return (
    <VStack gap={3} as="section">
      <Eyebrow>City</Eyebrow>
      <p className="muted settings-help">
        {capital(agent)} uses it for local context, such as weather and time.
        Kept until you change it.
      </p>
      <HStack className="form-row" gap={3} wrap="wrap">
        <TextInput label="City" value={city} onChange={setCity} />
        <TextInput label="Country" value={country} onChange={setCountry} />
      </HStack>
      {!!error && <ErrorNotice error={error} />}
      <HStack gap={2} wrap="wrap">
        <Button
          label="Save"
          variant="primary"
          isDisabled={!city.trim()}
          clickAction={() =>
            save({
              city: city.trim(),
              country: country.trim(),
              capturedAt: new Date().toISOString(),
              source: "manual",
            })
          }
        />
        {profile.location && (
          <Button
            label="Remove city"
            variant="ghost"
            clickAction={async () => {
              await save(null);
              setCity("");
              setCountry("");
            }}
          />
        )}
      </HStack>
      {saved && (
        <p role="status" className="muted settings-help">
          Saved
        </p>
      )}
    </VStack>
  );
}
