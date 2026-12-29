import { t } from "./language";
import { DesktopApi, ApiError, ownerPattern } from './api';
import { Receipts, type Receipt } from './storage';
import { isDesktopTool, validateDesktopInput, type DesktopToolName } from '../../contracts/desktop';

/** `ownerId` is the owner whose turn asked (contracts/family.md); a result's upload is sent in that owner. */
export interface Invocation { invocationId: string; toolCallId: string; deviceId: string; expiresAt: string; toolName: string; input: unknown; ownerId?: string }
export interface ExecutionContext { signal: AbortSignal; beforeEffect(): Promise<void>; ownerId?: string }
export type Execute = (name: DesktopToolName, input: Record<string, unknown>, context: ExecutionContext) => Promise<unknown>;
/** One serial worker, scoped to one authenticated account and installation. */
export class DeviceRunner {
  deviceId?: string;
  private registered?: string;
  private busy = false;
  /** Pending invocations should be fetched: a notice asked, or the device was just registered. */
  private wanted = false;
  private failures = 0;
  private retryAt = 0;
  /** The execution in progress, which a `deviceInvocations` notice re-checks for cancellation. */
  private running?: { invocationId: string; deviceId: string; controller: AbortController; signal: AbortSignal };
  private checking = false;
  private checkAgain = false;
  constructor(private readonly api: DesktopApi, private readonly installationId: string, private readonly receipts: Receipts,
    private readonly tools: () => string[], private readonly execute: Execute, private readonly activity: (message: () => string) => void) {}
  invalidate() { this.registered = undefined; this.deviceId = undefined; this.failures = 0; this.retryAt = 0; }
  /** A `deviceInvocations` notice for this device, or the change stream connecting (contracts/sync.md). */
  wake() { this.wanted = true; this.retryAt = 0; if (this.running) void this.checkRunning(); }
  /**
   * The server announces `deviceInvocations` for this device when a running call is cancelled
   * (contracts/sync.md); a running invocation no longer pending was cancelled, revoked or expired.
   */
  private async checkRunning() {
    if (this.checking) { this.checkAgain = true; return; }
    this.checking = true;
    try {
      do {
        this.checkAgain = false;
        const running = this.running;
        if (!running || running.signal.aborted) return;
        try {
          const current = await this.api.request<{ invocations: Invocation[] }>(`/devices/${running.deviceId}/tool-invocations?status=pending`, undefined, running.signal);
          if (!current.invocations.some(v => v.invocationId === running.invocationId)) running.controller.abort(new Error(t("desktop.runner.desktopInvocationCancelled")));
        } catch (e) { if (e instanceof ApiError && [401, 403, 404, 410].includes(e.status)) running.controller.abort(e); }
      } while (this.checkAgain);
    } finally { this.checking = false; }
  }
  /** Whether a tick would reach the server: a changed tool set to register, or invocations to fetch. Local only. */
  due() { return Date.now() >= this.retryAt && (this.wanted || this.registered !== JSON.stringify(this.tools())); }
  /** Registers a changed tool set and, when asked, runs the pending invocations; never polls. */
  async tick(signal: AbortSignal) {
    if (this.busy || signal.aborted || !this.due()) return;
    this.busy = true;
    try {
      await this.step(signal);
      this.failures = 0;
    } catch (error) {
      // Retried with backoff (1, 2, 4 … 30 s) by the next local tick, not on every one.
      if (!signal.aborted) { this.wanted = true; this.retryAt = Date.now() + Math.min(30_000, 1000 * 2 ** this.failures++); }
      throw error;
    } finally { this.busy = false; }
  }
  private async step(signal: AbortSignal) {
    const tools = this.tools(), signature = JSON.stringify(tools);
    if (this.registered !== signature) {
      const result = await this.api.request<{ deviceId: string }>('/devices/register', { installationId: this.installationId, tools }, signal);
      signal.throwIfAborted();
      this.deviceId = result.deviceId; this.registered = signature;
      // Calls may already wait for a tool that was just allowed.
      this.wanted = true;
    }
    const deviceId = this.deviceId!;
    if (!tools.length) { this.wanted = false; return; }
    if (!this.wanted) return;
    this.wanted = false;
    const pending = await this.api.request<{ invocations: Invocation[] }>(`/devices/${deviceId}/tool-invocations?status=pending`, undefined, signal);
    for (const invocation of pending.invocations) {
      signal.throwIfAborted();
      if (invocation.deviceId !== deviceId || !isDesktopTool(invocation.toolName) || !this.tools().includes(invocation.toolName) || !(Date.parse(invocation.expiresAt) > Date.now())) continue;
      const path = `/device-tool-invocations/${invocation.invocationId}`;
      try {
        const claim = await this.api.request<{ executionId: string; expiresAt: string }>(`${path}/claim`, { deviceId }, signal);
        signal.throwIfAborted();
        const controller = new AbortController();
        const deadline = setTimeout(() => controller.abort(new Error(t("desktop.runner.desktopInvocationExpired"))), Math.max(0, Date.parse(claim.expiresAt) - Date.now()));
        const executionSignal = AbortSignal.any([signal, controller.signal]);
        // Cancellation arrives as a `deviceInvocations` notice (wake → checkRunning), not a poll.
        this.running = { invocationId: invocation.invocationId, deviceId, controller, signal: executionSignal };
        try {
          let receipt = this.receipts.get(invocation.invocationId);
          if (receipt && receipt.executionId !== claim.executionId) throw new Error(t("desktop.runner.desktopExecutionIdentityChanged"));
          if (!receipt) {
            // The persisted sentinel survives a crash between a side effect and saving its result.
            receipt = { executionId: claim.executionId, success: false, error: t("desktop.runner.previousExecutionMayHaveHappened") };
            this.receipts.put(invocation.invocationId, receipt);
            try {
              const input = validateDesktopInput(invocation.toolName, invocation.input);
              this.activity(() => t("desktop.action.status", { tool: invocation.toolName.replace('impo_desktop_', '') }));
              const output = await this.execute(invocation.toolName, input, {
                signal: executionSignal,
                ...(typeof invocation.ownerId === 'string' && ownerPattern.test(invocation.ownerId) ? { ownerId: invocation.ownerId.toLowerCase() } : {}),
                beforeEffect: async () => {
                  executionSignal.throwIfAborted();
                  if (!this.tools().includes(invocation.toolName)) throw new Error(t("desktop.runner.desktopAccessWasDisabled"));
                  await this.api.request(`${path}/claim`, { deviceId }, executionSignal);
                  executionSignal.throwIfAborted();
                },
              });
              if (Buffer.byteLength(JSON.stringify(output), 'utf8') > 48000) throw new Error(t("desktop.runner.desktopResultTooLargeRequest"));
              receipt = { executionId: claim.executionId, success: true, output };
            } catch (error) {
              receipt = { executionId: claim.executionId, success: false, error: executionSignal.aborted ? t("desktop.runner.executionStoppedEffectsMayAlready") : String((error as Error).message || error).slice(0, 4000) };
            }
            this.receipts.put(invocation.invocationId, receipt);
          }
          signal.throwIfAborted();
          if (!this.tools().includes(invocation.toolName)) continue;
          await this.api.request(`${path}/result`, { deviceId, ...receipt }, signal);
          this.activity(() => receipt.success ? t("desktop.runner.lastActionCompleted") : receipt.error || t("desktop.runner.actionFailed"));
        } finally { this.running = undefined; clearTimeout(deadline); }
      } catch (error) {
        if (error instanceof ApiError && [404, 410].includes(error.status)) continue;
        throw error;
      }
    }
  }
}
