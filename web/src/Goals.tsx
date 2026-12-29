import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Trash2 } from "lucide-react";
import { t as tr, interfaceLanguage } from "./i18n/runtime";
import { CheckboxInput, Confirm, ErrorNotice, HStack, Loading, VStack } from "./ui";
import { useApiQuery, useSession } from "./session";
import { personalAgentReference } from "./personal-agent";
import type { UserModel } from "./api/types";

const day = (value: string) =>
  new Date(value).toLocaleDateString(interfaceLanguage(), { month: "short", day: "numeric" });

export function GoalSection() {
  const { api } = useSession();
  const cache = useQueryClient();
  const model = useApiQuery<UserModel>("/user-model");
  const agent = personalAgentReference();
  const [leaving, setLeaving] = useState<ReadonlySet<string>>(() => new Set());
  const [error, setError] = useState<unknown>();
  const goals = (model.data?.threads ?? []).filter((goal) => goal.goal !== false && !leaving.has(goal.id));

  async function leave(id: string, request: () => Promise<unknown>) {
    setError(undefined);
    setLeaving((known) => new Set([...known, id]));
    try {
      await request();
      await cache.cancelQueries({ queryKey: ["/user-model"] });
      cache.setQueryData<UserModel>(["/user-model"], (kept) =>
        kept && { ...kept, threads: kept.threads.filter((goal) => goal.id !== id) });
      void cache.invalidateQueries({ queryKey: ["/user-model"] });
    } catch (e) {
      setError(e);
    } finally {
      setLeaving((known) => new Set([...known].filter((value) => value !== id)));
    }
  }
  const finish = (id: string) => leave(id, () => api.mutate(`/user-model/threads/${id}`, { status: "done" }, "PATCH"));
  const remove = (id: string) => leave(id, () => api.mutate(`/user-model/threads/${id}`, {}, "DELETE"));

  return (
    <VStack gap={1} as="section" aria-label={tr("goals.title")} className="trigger-section goal-section">
      <HStack gap={2} vAlign="center" className="trigger-section-header">
        <span className="eyebrow grow" role="heading" aria-level={2}>{tr("goals.title")} <span className="trigger-count">{goals.length}</span></span>
      </HStack>
      {!!error && <ErrorNotice error={error} />}
      {!model.data && (model.error
        ? <ErrorNotice error={model.error} retry={() => void model.refetch()} />
        : <Loading />)}
      {model.data && !goals.length && <p className="muted trigger-status">{tr("goals.empty")}</p>}
      {goals.map((goal) => (
        <HStack key={goal.id} className="goal-row" gap={2} vAlign="start" data-testid="goal.row">
          <CheckboxInput label={tr("goals.done", { title: goal.title })} isLabelHidden value={false}
            onChange={() => void finish(goal.id)} data-testid="goal.done" />
          <VStack gap={1} className="grow goal-text">
            <span className="goal-title" dir="auto">{goal.title}</span>
            {goal.summary && <span className="muted" dir="auto">{goal.summary}</span>}
            {goal.endsAt && <small className="muted">{tr("aboutYou.dueValue", { value: day(goal.endsAt) })}</small>}
          </VStack>
          <Confirm
            title={tr("goals.removeTitle")}
            description={tr("goals.removeBody", { agent, title: goal.title })}
            label={tr("goals.remove")}
            icon={<Trash2 />}
            action={async () => { void remove(goal.id); }}
          />
        </HStack>
      ))}
    </VStack>
  );
}
