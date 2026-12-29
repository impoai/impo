import { record, type Message } from "./types";

export const taskResultPart = "data-impo-task-result";
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

export function taskResultLink(message: Pick<Message, "role" | "status" | "parts" | "body">) {
  if (message.role !== "assistant" || message.status !== "completed" || message.body === "unavailable") return;
  const data = record(message.parts?.find((part) => part.type === taskResultPart)?.data);
  if (typeof data?.taskId !== "string" || !uuid.test(data.taskId) || typeof data.title !== "string" || !data.title.trim()) return;
  return {
    taskId: data.taskId,
    title: data.title.trim(),
    scheduled: typeof data.scheduleId === "string" && uuid.test(data.scheduleId),
    ...(data.followUp === true ? { followUp: true } : {}),
  };
}

export function unreadReply(message: Message): boolean {
  if (message.role !== "assistant") return false;
  const result = taskResultLink(message);
  return !result || (result.scheduled && !result.followUp);
}
