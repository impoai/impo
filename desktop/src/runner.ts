import { DesktopApi, ApiError } from './api';
import { Receipts, type Receipt } from './storage';
import { isDesktopTool, validateDesktopInput, type DesktopToolName } from '../../contracts/desktop';

export interface Invocation { invocationId: string; toolCallId: string; deviceId: string; expiresAt: string; toolName: string; input: unknown }
export interface ExecutionContext { signal: AbortSignal; beforeEffect(): Promise<void> }
export type Execute = (name: DesktopToolName, input: Record<string, unknown>, context: ExecutionContext) => Promise<unknown>;
/** One serial worker, scoped to one authenticated account and installation. */
export class DeviceRunner {
  deviceId?: string;
  private registered?: string;
  private busy = false;
  constructor(private readonly api: DesktopApi, private readonly installationId: string, private readonly receipts: Receipts,
    private readonly tools: () => string[], private readonly execute: Execute, private readonly activity: (message: string) => void) {}
  invalidate() { this.registered = undefined; this.deviceId = undefined; }
  async tick(signal: AbortSignal) {
    if (this.busy || signal.aborted) return;
    this.busy = true;
    try {
      const tools = this.tools(), signature = JSON.stringify(tools);
      if (this.registered !== signature) {
        const result = await this.api.request<{ deviceId: string }>('/devices/register', { installationId: this.installationId, tools }, signal);
        signal.throwIfAborted();
        this.deviceId = result.deviceId; this.registered = signature;
      }
      const deviceId = this.deviceId!;
      if (!tools.length) return;
      const pending = await this.api.request<{ invocations: Invocation[] }>(`/devices/${deviceId}/tool-invocations?status=pending`, undefined, signal);
      for (const invocation of pending.invocations) {
        signal.throwIfAborted();
        if (invocation.deviceId !== deviceId || !isDesktopTool(invocation.toolName) || !this.tools().includes(invocation.toolName) || !(Date.parse(invocation.expiresAt) > Date.now())) continue;
        const path = `/device-tool-invocations/${invocation.invocationId}`;
        try {
          const claim = await this.api.request<{ executionId: string; expiresAt: string }>(`${path}/claim`, { deviceId }, signal);
          signal.throwIfAborted();
          const controller = new AbortController();
          const deadline = setTimeout(() => controller.abort(new Error('Desktop invocation expired')), Math.max(0, Date.parse(claim.expiresAt) - Date.now()));
          const executionSignal = AbortSignal.any([signal, controller.signal]);
          // A disappearing pending invocation means cancellation, revocation or expiration.
          let checking = false;
          const monitor = setInterval(async () => {
            if (checking || executionSignal.aborted) return;
            checking = true;
            try {
              const current = await this.api.request<{ invocations: Invocation[] }>(`/devices/${deviceId}/tool-invocations?status=pending`, undefined, executionSignal);
              if (!current.invocations.some(v => v.invocationId === invocation.invocationId)) controller.abort(new Error('Desktop invocation cancelled'));
            } catch (e) { if (e instanceof ApiError && [401, 403, 404, 410].includes(e.status)) controller.abort(e); }
            finally { checking = false; }
          }, 1500);
          try {
            let receipt = this.receipts.get(invocation.invocationId);
            if (receipt && receipt.executionId !== claim.executionId) throw new Error('Desktop execution identity changed');
            if (!receipt) {
              // The persisted sentinel survives a crash between a side effect and saving its result.
              receipt = { executionId: claim.executionId, success: false, error: 'The previous execution may have happened. Its outcome is unknown; inspect the computer before trying again.' };
              this.receipts.put(invocation.invocationId, receipt);
              try {
                const input = validateDesktopInput(invocation.toolName, invocation.input);
                this.activity(`Running ${invocation.toolName.replace('impo_desktop_', '')}`);
                const output = await this.execute(invocation.toolName, input, {
                  signal: executionSignal,
                  beforeEffect: async () => {
                    executionSignal.throwIfAborted();
                    if (!this.tools().includes(invocation.toolName)) throw new Error('Desktop access was disabled');
                    await this.api.request(`${path}/claim`, { deviceId }, executionSignal);
                    executionSignal.throwIfAborted();
                  },
                });
                if (Buffer.byteLength(JSON.stringify(output), 'utf8') > 48000) throw new Error('Desktop result is too large. Request a smaller result; the action may already have completed.');
                receipt = { executionId: claim.executionId, success: true, output };
              } catch (error) {
                receipt = { executionId: claim.executionId, success: false, error: executionSignal.aborted ? 'Execution stopped; effects may already have occurred. Inspect before retrying.' : String((error as Error).message || error).slice(0, 4000) };
              }
              this.receipts.put(invocation.invocationId, receipt);
            }
            signal.throwIfAborted();
            if (!this.tools().includes(invocation.toolName)) continue;
            await this.api.request(`${path}/result`, { deviceId, ...receipt }, signal);
            this.activity(receipt.success ? 'Last action completed' : receipt.error || 'Action failed');
          } finally { clearInterval(monitor); clearTimeout(deadline); }
        } catch (error) {
          if (error instanceof ApiError && [404, 410].includes(error.status)) continue;
          throw error;
        }
      }
    } finally { this.busy = false; }
  }
}
