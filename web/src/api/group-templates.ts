import type { GroupPicture } from "../group-picture";
import type { ImpoClient } from "./client";

export type GroupTemplate = {
  id: string;
  name: string;
  description: string;
  skills: { id: string; file: string; command: string; description: string }[];
  picture?: GroupPicture | null;
  section?: { id: string; name: string } | null;
  help?: string | null;
  openers?: string[] | null;
};

export const getGroupTemplates = (api: ImpoClient, signal: AbortSignal) =>
  api.get<{ templates: GroupTemplate[] }>("/group-templates", signal);
