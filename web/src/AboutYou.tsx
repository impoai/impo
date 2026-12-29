import { t as tr, interfaceLanguage } from "./i18n/runtime";
import { useSavedFeedback } from "./use-saved-feedback";
import { useEffect, useState } from "react";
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
        aria-label={tr("settings.memory")}
        value={tab}
        onChange={setTab}
        hasDivider
      >
        <Tab
          value="overview"
          label={tr("aboutYou.overview")}
          panelId="memory-overview-panel"
          className="memory-tab"
        />
        <Tab
          value="memories"
          label={tr("aboutYou.memories")}
          panelId="memory-facts-panel"
          className="memory-tab"
        />
      </TabList>
      <VStack
        className="memory-panel"
        role="tabpanel"
        id="memory-overview-panel"
        aria-label={tr("aboutYou.overview")}
        hidden={tab !== "overview"}
        gap={0}
      >
        {tab === "overview" && <Overview agent={agent} />}
      </VStack>
      <VStack
        className="memory-panel"
        role="tabpanel"
        id="memory-facts-panel"
        aria-label={tr("aboutYou.memories")}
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
  new Date(value).toLocaleDateString(interfaceLanguage(), {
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
      label={tr("aboutYou.tellAgentMoreAboutYou", { agent })}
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
          title={tr("aboutYou.nothingHereYet")}
          body={tr("aboutYou.asYouTalkWithAgent", { agent })}
        />
      </VStack>
    );
  return (
    <VStack gap={6}>
      {tellMore}
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2} as="section" aria-labelledby="about-commitments">
        <Eyebrow>
          <span id="about-commitments">{tr("aboutYou.openCommitments")}</span>
        </Eyebrow>
        {!open.length && (
          <p className="muted">
            {tr("aboutYou.nothingOpen")} {capital(agent)} {tr("aboutYou.remindsYouWhenSomethingDue")}
          </p>
        )}
        {open.map((c) => (
          <VStack key={c.id} className="memory-row" gap={3}>
            <VStack gap={1}>
              <strong>
                {c.direction === "mine"
                  ? tr("aboutYou.youOweValue", { value: c.counterpart ?? tr("common.someone").toLocaleLowerCase(interfaceLanguage()) })
                  : tr("aboutYou.valueOwesYou", { value: c.counterpart ?? tr("common.someone") })}
              </strong>
              <span>{c.what}</span>
            </VStack>
            <HStack hAlign="between" vAlign="center" gap={3} wrap="wrap">
              <small className="muted">
                {!c.dueAt
                  ? tr("aboutYou.noDueDate")
                  : Date.parse(c.dueAt) < Date.now()
                    ? tr("aboutYou.overdueSinceValue", { value: day(c.dueAt) })
                    : tr("aboutYou.dueValue", { value: day(c.dueAt) })}
              </small>
              <HStack gap={2}>
                <Button
                  label={tr("aboutYou.done")}
                  icon={<Check />}
                  variant="secondary"
                  clickAction={() => close(c.id, "done")}
                />
                <Button
                  label={tr("aboutYou.wonTHappen")}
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
              <s>{c.what}</s> · {c.status === "done" ? tr("aboutYou.done") : tr("aboutYou.wonTHappen")}
              {c.closedAt ? tr("aboutYou.value", { value: day(c.closedAt) }) : ""}
            </span>
            <Confirm
              title={tr("aboutYou.removeThisCommitment")}
              description={tr("aboutYou.valueWillNoLongerSee", { value: capital(agent) })}
              label={tr("familySettings.remove")}
              icon={<Trash2 />}
              action={forget(`commitments/${c.id}`)}
            />
          </HStack>
        ))}
      </VStack>
      <VStack gap={2} as="section" aria-labelledby="about-threads">
        <Eyebrow>
          <span id="about-threads">{tr("aboutYou.working")}</span>
        </Eyebrow>
        {!threads.length && <p className="muted">{tr("aboutYou.nothingYet")}</p>}
        {threads.map((t) => (
          <VStack key={t.id} className="memory-row" gap={2}>
            <strong>{t.title}</strong>
            {t.summary && <span>{t.summary}</span>}
            <HStack hAlign="between" vAlign="center" gap={3}>
              <small className="muted">
                {t.status === "paused" ? tr("aboutYou.paused") : ""}{tr("aboutYou.lastMentioned")}{" "}
                {day(t.lastActivityAt)}
              </small>
              <Confirm
                title={tr("aboutYou.removeThis")}
                description={tr("aboutYou.valueWillStopTreatingTitle", { value: capital(agent), title: t.title })}
                label={tr("familySettings.remove")}
                icon={<Trash2 />}
                action={forget(`threads/${t.id}`)}
              />
            </HStack>
          </VStack>
        ))}
      </VStack>
      <VStack gap={2} as="section" aria-labelledby="about-people">
        <Eyebrow>
          <span id="about-people">{tr("aboutYou.people")}</span>
        </Eyebrow>
        {!people.length && <p className="muted">{tr("aboutYou.nobodyYet")}</p>}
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
              title={tr("aboutYou.removeName", { name: p.name })}
              description={tr("aboutYou.valueWillForgetWhoName", { value: capital(agent), name: p.name })}
              label={tr("familySettings.remove")}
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
  const { city: storedCity = "", country: storedCountry = "", capturedAt } = profile.location ?? {};
  const [city, setCity] = useState(storedCity);
  const [country, setCountry] = useState(storedCountry);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useSavedFeedback();
  useEffect(() => {
    setCity(storedCity);
    setCountry(storedCountry);
  }, [storedCity, storedCountry, capturedAt]);
  async function save(location: Profile["location"] | null) {
    if (pending) return;
    setPending(true);
    setError(undefined);
    setSaved(false);
    try {
      await saveProfile(api, cache, { location });
      if (!api.controller.signal.aborted) setSaved(true);
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }
  return (
    <VStack gap={3} as="section">
      <Eyebrow>{tr("aboutYou.city")}</Eyebrow>
      <p className="muted settings-help">
        {capital(agent)} {tr("aboutYou.usesLocalContextSuchAs")}
      </p>
      <HStack className="form-row" gap={3} wrap="wrap">
        <TextInput label={tr("aboutYou.city")} value={city} isDisabled={pending} onChange={(value) => { setCity(value); setSaved(false); }} />
        <TextInput label={tr("aboutYou.country")} value={country} isDisabled={pending} onChange={(value) => { setCountry(value); setSaved(false); }} />
      </HStack>
      {!!error && <ErrorNotice error={error} />}
      <HStack gap={2} wrap="wrap">
        <Button
          label={tr("settings.save")}
          variant="primary"
          isDisabled={pending || !city.trim()}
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
            label={tr("aboutYou.removeCity")}
            variant="ghost"
            isDisabled={pending}
            clickAction={() => save(null)}
          />
        )}
      </HStack>
      {saved && (
        <p key={saved} role="status" className="muted settings-help saved-feedback">
          {tr("settings.saved")}
        </p>
      )}
    </VStack>
  );
}
