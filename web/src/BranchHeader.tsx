import { t } from "./i18n/runtime";
import { useNavigate } from "react-router";
import { GitBranch } from "lucide-react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { VStack, HStack, Button } from "./ui";
import type { Branch } from "./api/types";

/** What the header says under its line: the summary, a spinner while it is written, the excerpt if it failed. */
export function branchDetail(branch: Branch): string {
  if (branch.status === "ready" && branch.summary) return branch.summary;
  if (branch.status === "summarizing") return t("branchHeader.summarizing");
  return branch.excerpt;
}

/**
 * The top of a branch's history (contracts/branches.md): "Branched from Main
 * Chat", which opens Main Chat, and the summary of the reply it started from.
 */
export function BranchHeader({ branch }: { branch: Branch }) {
  const navigate = useNavigate();
  const summarizing = branch.status === "summarizing";
  return (
    <VStack className="branch-header chat-content-width" gap={1}>
      <Button
        className="branch-source"
        variant="ghost"
        size="sm"
        icon={<GitBranch />}
        label={t("branchHeader.branchedFromMainChat")}
        tooltip={t("branchHeader.openMainChat")}
        onClick={() => navigate("/")}
      />
      <HStack className="branch-summary" gap={2} vAlign="center">
        {summarizing && <Spinner size="sm" shade="subtle" />}
        <p role={summarizing ? "status" : undefined}>{branchDetail(branch)}</p>
      </HStack>
    </VStack>
  );
}
