import { t } from "../i18n/runtime";
import type { DesktopState } from "../../../contracts/desktop";
import { ImpoClient } from "./client";
import { Outbox, type PendingCommand, type StorageLike } from "./outbox";

export interface DeviceRecovery {
  id: string;
  conversationId: string;
  messageId: string;
  deviceId: string;
  toolName: string;
  title: string;
  detail: string;
  status:
    | "pending"
    | "running"
    | "completed"
    | "cancelled"
    | "expired"
    | "failed";
  createdAt: string;
  updatedAt?: string;
  expiresAt: string;
  submissionId?: string;
}

export interface DeviceRecoveryReceipt {
  recovery: DeviceRecovery;
  messageId: string;
  submissionId: string;
}

/** Watching an admitted submission only restores its stream; it never submits work. */
export function newlyObservedRecoverySubmissions<
  T extends Pick<DeviceRecovery, "submissionId">,
>(recoveries: readonly T[], observed: Set<string>): string[] {
  const unseen: string[] = [];
  for (const { submissionId } of recoveries) {
    if (!submissionId || observed.has(submissionId)) continue;
    observed.add(submissionId);
    unseen.push(submissionId);
  }
  return unseen;
}

interface RecoveryCommand extends PendingCommand {
  previousSubmissionId?: string;
  previousRecoveryUpdatedAt?: string;
}

export function recoveryAvailability(
  recovery: DeviceRecovery,
  desktop?: DesktopState,
  now = Date.now(),
  retryingUnconfirmed = false,
): { canContinue: boolean; guidance: string } {
  if (
    recovery.status !== "pending" &&
    !(recovery.status === "running" && retryingUnconfirmed)
  )
    return { canContinue: false, guidance: "" };
  if (!retryingUnconfirmed && Date.parse(recovery.expiresAt) <= now)
    return {
      canContinue: false,
      guidance:
        t("deviceRecoveries.thisRequestHasExpiredAsk"),
    };
  if (
    !desktop?.connected ||
    (desktop.registeredDeviceId ?? desktop.deviceId) !== recovery.deviceId
  )
    return {
      canContinue: false,
      guidance:
        t("deviceRecoveries.openImpoDeviceThatReceived"),
    };
  if (desktop.preferences.paused)
    return {
      canContinue: false,
      guidance:
        t("deviceRecoveries.resumeComputerAccessSettingsContinue"),
    };
  if (recovery.toolName === "impo_desktop_files" && !desktop.preferences.files)
    return {
      canContinue: false,
      guidance: t("deviceRecoveries.enableFilesComputerAccessSettings"),
    };
  if (
    recovery.toolName === "impo_desktop_files" &&
    !desktop.preferences.roots.length
  )
    return {
      canContinue: false,
      guidance: t("deviceRecoveries.chooseFolderComputerAccessSettings"),
    };
  return {
    canContinue: true,
    guidance: t("deviceRecoveries.keepImpoRunningWhileThis"),
  };
}

/** A retry reuses its exact command, including after reload or a lost response. */
export class DeviceRecoveryCommands {
  constructor(
    private api: ImpoClient,
    private storage: StorageLike,
  ) {}

  private outbox(id: string) {
    return new Outbox(this.api.account, `device-recovery:${id}`, this.storage);
  }

  private clearMatching(box: Outbox, command: PendingCommand | null) {
    if (
      command &&
      box.read()?.body.clientMessageId === command.body.clientMessageId
    )
      box.clear();
  }

  reconcile(recovery: DeviceRecovery) {
    const box = this.outbox(recovery.id);
    const pending = box.read() as RecoveryCommand | null;
    // Running proves only that admission was stored, not that its workflow was
    // signalled. Keep an uncertain command available for the same-key retry.
    // A new submission returning to pending proves that attempt already ended.
    // Compare server versions, not this computer's clock. Missing versions are
    // uncertain, and an older tab's snapshot must never retire a newer command.
    if (
      pending &&
      Date.parse(recovery.updatedAt || "") >
        Date.parse(pending.previousRecoveryUpdatedAt || "") &&
      ((recovery.status !== "pending" && recovery.status !== "running") ||
        (recovery.status === "pending" &&
          !!recovery.submissionId &&
          recovery.submissionId !== pending.previousSubmissionId))
    )
      this.clearMatching(box, pending);
  }

  /**
   * A request that left the list has ended, so its attempt is no longer
   * uncertain. Returns whether an unacknowledged Continue was retired.
   */
  forget(id: string) {
    const box = this.outbox(id);
    const pending = !!box.read();
    box.clear();
    return pending;
  }

  hasPending(recovery: DeviceRecovery) {
    this.reconcile(recovery);
    return !!this.outbox(recovery.id).read();
  }

  async continue(recovery: DeviceRecovery, desktop?: DesktopState) {
    this.api.controller.signal.throwIfAborted();
    this.reconcile(recovery);
    const box = this.outbox(recovery.id);
    let command = box.read() as RecoveryCommand | null;
    const availability = recoveryAvailability(
      recovery,
      desktop,
      Date.now(),
      !!command,
    );
    if (!availability.canContinue)
      throw new Error(
        availability.guidance || t("deviceRecoveries.thisRequestCannotBeContinued"),
      );
    if (!command) {
      command = {
        path: `/device-recoveries/${encodeURIComponent(recovery.id)}/continue`,
        body: {
          deviceId: desktop!.registeredDeviceId ?? desktop!.deviceId,
          clientMessageId: crypto.randomUUID(),
        },
        createdAt: new Date().toISOString(),
        previousSubmissionId: recovery.submissionId,
        previousRecoveryUpdatedAt: recovery.updatedAt,
        preserveComposer: true,
      };
      box.save(command);
    }
    if (
      command.body.deviceId !==
      (desktop!.registeredDeviceId ?? desktop!.deviceId)
    )
      throw new Error(t("deviceRecoveries.continueThisRequestOriginalDevice"));
    const receipt = await this.api.mutate<DeviceRecoveryReceipt>(
      command.path,
      command.body,
    );
    this.api.controller.signal.throwIfAborted();
    this.clearMatching(box, command);
    return receipt;
  }

  async cancel(recovery: DeviceRecovery) {
    const box = this.outbox(recovery.id);
    const command = box.read();
    const result = await this.api.mutate<{ recovery: DeviceRecovery }>(
      `/device-recoveries/${encodeURIComponent(recovery.id)}/cancel`,
    );
    this.api.controller.signal.throwIfAborted();
    this.clearMatching(box, command);
    return result.recovery;
  }
}
