import { t } from "./i18n/runtime";
import type { Connector } from "./api/types";

interface SetupRow {
  id: "rewind" | "connect" | "create" | "join";
  title: string;
  detail?: string;
  toolkits?: string[];
}

export function setupRows({
  connectors,
  canRecord,
  canCreate,
}: {
  connectors: Pick<Connector, "toolkit" | "status">[] | undefined;
  canRecord: boolean;
  canCreate: boolean;
}): SetupRow[] {
  const rows: SetupRow[] = [
    {
      id: "rewind",
      title: t("mainChatOpening.captureYourDay"),
      detail: canRecord ? undefined : t("mainChatOpening.recordWithIphoneAndroidOr"),
    },
  ];
  if (connectors) {
    const linked = (toolkit: string) =>
      connectors.some((connector) =>
        connector.toolkit === toolkit && (connector.status === "connected" || connector.status === "expired"),
      );
    const gmail = linked("gmail");
    const calendar = linked("googlecalendar");
    if (!gmail || !calendar) {
      const title = !gmail && !calendar ? t("mainChatOpening.connectGmailOrCalendar") : !gmail ? t("mainChatOpening.connectGmail") : t("mainChatOpening.connectYourCalendar");
      rows.push({ id: "connect", title, toolkits: [...(!gmail ? ["gmail"] : []), ...(!calendar ? ["googlecalendar"] : [])] });
    }
  }
  if (canCreate) rows.push({ id: "create", title: t("circle.create") });
  rows.push({ id: "join", title: t("spacesPage.joinWithInviteCode") });
  return rows;
}
