import type { DesktopRewindScope } from "../../contracts/desktop";

export interface DeviceNote {
  sessionId: string;
  source: "desktop" | "watch" | "phone";
  startedAt: string;
  endedAt: string | null;
  status: "recording" | "ended" | "summarizing" | "summarized" | "empty" | "failed" | "stopped";
  title: string | null;
  summary: string | null;
  transcriptionIncomplete: boolean;
  partCount: number;
  updatedAt: string;
}
export interface DeviceNotePart {
  partId: string;
  sequence: number;
  startedAt: string;
  endedAt: string;
  text: string;
  failed?: boolean;
}
export interface NoteAccess {
  enabled: boolean;
  decided: boolean;
  pending: boolean;
  enabling: boolean;
  availability: "checking" | "ready" | "offline" | "unsupported" | "ai" | "failed";
  deleting: string[];
}
export type NoteAction = DesktopRewindScope & {
  action: "enable" | "disable" | "refresh" | "delete" | "retry";
  id?: string;
};
export type NoteStatus = "queued" | "synced" | "waiting" | "failed" | "stopped" | "deleted";

declare module "../../contracts/desktop" {
  interface DesktopBridge {
    rewindNotes?(input: NoteAction): Promise<NoteAccess>;
  }
  interface DesktopRewindState {
    noteAccess?: NoteAccess;
  }
  interface DeviceRecording {
    noteStatus?: NoteStatus;
    missingSpeech?: boolean;
  }
  interface DevicePage {
    cloud?: DeviceNote;
  }
}
