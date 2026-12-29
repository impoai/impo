import { t } from "./i18n/runtime";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { LiveView } from "./GadgetLive";
import { callReturnPath } from "./conversation-call";
import { personalAgentName } from "./personal-agent";

/** A real-time voice conversation with the agent in the source conversation (contracts/client-protocol.md, Call). */
export default function Call() {
  const navigate = useNavigate();
  const location = useLocation();
  const [params] = useSearchParams();
  const taskId = params.get("taskId") ?? undefined;
  const name = params.get("name") || personalAgentName();
  const returnPath = callReturnPath(taskId ?? null, params.get("gadget"), params.get("view"));
  return (
    <LiveView
      title={t("call.nameCall", { name })}
      name={name}
      ticketPath="/calls"
      taskId={taskId}
      doneLabel={taskId ? t("call.backTask") : t("call.backChat")}
      onDone={() => navigate(returnPath, { state: location.state })}
    />
  );
}
