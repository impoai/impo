import type { Connector } from "./api/types";

/** A set-up row above the scenarios (contracts/main-chat-opening.md). */
export interface SetupRow {
  id: "connect" | "rewind";
  title: string;
  detail: string;
}

/**
 * The set-up rows an empty Main Chat shows, in order. `connectors` and `rewinds` are undefined while
 * unknown, and their row is then left out rather than guessed. Web has no phone calendar and no Health.
 */
export function setupRows({
  connectors,
  rewinds,
  canRecord,
}: {
  connectors: Pick<Connector, "toolkit" | "status">[] | undefined;
  rewinds: number | undefined;
  /** The Mac app records Rewinds; a browser cannot, so its row points to the apps. */
  canRecord: boolean;
}): SetupRow[] {
  const rows: SetupRow[] = [];
  if (connectors) {
    const has = (toolkit: string) =>
      connectors.some(
        (c) =>
          c.toolkit === toolkit &&
          (c.status === "connected" || c.status === "expired"),
      );
    const gmail = has("gmail"),
      calendar = has("googlecalendar");
    if (!gmail || !calendar)
      rows.push(
        !gmail && !calendar
          ? {
              id: "connect",
              title: "Connect Gmail and Calendar",
              detail: "Let Impo read your inbox and schedule when you ask",
            }
          : !gmail
            ? {
                id: "connect",
                title: "Connect Gmail",
                detail: "Let Impo read your inbox when you ask",
              }
            : {
                id: "connect",
                title: "Connect your calendar",
                detail: "Let Impo read your schedule when you ask",
              },
      );
  }
  if (rewinds === 0)
    rows.push(
      canRecord
        ? {
            id: "rewind",
            title: "Start a Rewind",
            detail:
              "Capture every second of your day. Impo turns it into notes.",
          }
        : {
            id: "rewind",
            title: "Rewind with Impo on your phone",
            detail:
              "Capture every second of your day with the iPhone, Android or Mac app",
          },
    );
  return rows;
}
