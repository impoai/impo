import test from "node:test";
import assert from "node:assert/strict";
import type { DesktopState } from "../../contracts/desktop.ts";
import { ImpoClient } from "../src/api/client.ts";
import { clearAccountStorage } from "../src/api/outbox.ts";
import { ConversationController } from "../src/api/conversation.ts";
import {
  DeviceRecoveryCommands,
  newlyObservedRecoverySubmissions,
  recoveryAvailability,
  type DeviceRecovery,
} from "../src/api/device-recoveries.ts";

const recovery: DeviceRecovery = {
  id: "recovery-1",
  conversationId: "main-alice",
  messageId: "original-message",
  deviceId: "alice-mac",
  toolName: "impo_desktop_files",
  title: "Read a file",
  detail: "Read notes.txt on your Mac.",
  status: "pending",
  createdAt: "2026-10-16T00:00:00Z",
  updatedAt: "2026-10-16T00:00:00Z",
  expiresAt: "2099-10-23T00:00:00Z",
};
const desktop: DesktopState = {
  deviceId: "alice-mac",
  connected: true,
  preferences: {
    paused: false,
    files: true,
    shell: false,
    screen: false,
    input: false,
    open: false,
    roots: ["/allowed"],
  },
  permissions: { screen: "unknown", accessibility: "unknown" },
  activity: "Ready",
};

test("polling observes an accepted continuation once after a lost response, including terminal and repeated-timeout states", () => {
  const observed = new Set<string>();
  assert.deepEqual(newlyObservedRecoverySubmissions([recovery], observed), []);
  const running = {
    ...recovery,
    status: "running" as const,
    submissionId: "accepted-1",
  };
  assert.deepEqual(newlyObservedRecoverySubmissions([running], observed), [
    "accepted-1",
  ]);
  assert.deepEqual(
    newlyObservedRecoverySubmissions(
      [{ ...running, status: "completed" }],
      observed,
    ),
    [],
  );
  assert.deepEqual(
    newlyObservedRecoverySubmissions(
      [{ ...recovery, submissionId: "accepted-2" }],
      observed,
    ),
    ["accepted-2"],
  );
  assert.deepEqual(
    newlyObservedRecoverySubmissions(
      [{ ...running, status: "completed", submissionId: "missed-running" }],
      observed,
    ),
    ["missed-running"],
  );
  assert.deepEqual(
    newlyObservedRecoverySubmissions([running], new Set()),
    ["accepted-1"],
    "A new account/session has its own stream observations",
  );
});
function storage(): Storage {
  return Object.defineProperties(
    {},
    {
      getItem: {
        value(this: Record<string, string>, key: string) {
          return this[key] ?? null;
        },
      },
      setItem: {
        value(this: Record<string, string>, key: string, value: string) {
          this[key] = value;
        },
      },
      removeItem: {
        value(this: Record<string, string>, key: string) {
          delete this[key];
        },
      },
    },
  ) as Storage;
}

test("only the connected original desktop can continue; browsers and other devices cannot", () => {
  assert.equal(recoveryAvailability(recovery).canContinue, false);
  assert.equal(
    recoveryAvailability(recovery, { ...desktop, deviceId: "another-mac" })
      .canContinue,
    false,
  );
  assert.equal(
    recoveryAvailability(recovery, { ...desktop, connected: false })
      .canContinue,
    false,
  );
  assert.equal(
    recoveryAvailability(recovery, {
      ...desktop,
      preferences: { ...desktop.preferences, paused: true },
    }).canContinue,
    false,
  );
  assert.equal(
    recoveryAvailability(recovery, {
      ...desktop,
      preferences: { ...desktop.preferences, files: false },
    }).canContinue,
    false,
  );
  assert.equal(
    recoveryAvailability(recovery, {
      ...desktop,
      preferences: { ...desktop.preferences, roots: [] },
    }).canContinue,
    false,
  );
  assert.match(
    recoveryAvailability(recovery, {
      ...desktop,
      deviceId: undefined,
      registeredDeviceId: recovery.deviceId,
      preferences: { ...desktop.preferences, paused: true },
    }).guidance,
    /Resume computer access/,
  );
  assert.equal(
    recoveryAvailability({ ...recovery, status: "running" }, desktop)
      .canContinue,
    false,
  );
  assert.equal(
    recoveryAvailability(recovery, desktop, Date.parse("2100-01-01"))
      .canContinue,
    false,
  );
  assert.equal(recoveryAvailability(recovery, desktop).canContinue, true);
});

test("an uncertain Continue survives reload, reuses the exact body, and sends no invented user text", async () => {
  const saved = storage();
  const bodies: unknown[] = [];
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (path, init) => {
      assert.equal(path, "/api/v1/device-recoveries/recovery-1/continue");
      bodies.push(JSON.parse(String(init?.body)));
      if (bodies.length === 1) throw new Error("lost acceptance");
      return Response.json({
        recovery: { ...recovery, status: "running", submissionId: "resume-1" },
        messageId: "continue-1",
        submissionId: "resume-1",
      });
    },
  );
  await assert.rejects(
    new DeviceRecoveryCommands(api, saved).continue(recovery, desktop),
  );
  const reopened = new DeviceRecoveryCommands(api, saved);
  assert.equal(reopened.hasPending(recovery), true);
  await reopened.continue(recovery, desktop);
  assert.deepEqual(bodies[0], bodies[1]);
  assert.deepEqual(Object.keys(bodies[0] as object).sort(), [
    "clientMessageId",
    "deviceId",
  ]);
  assert.equal((bodies[0] as { deviceId: string }).deviceId, desktop.deviceId);
  assert.equal(reopened.hasPending(recovery), false);
  api.close();
});

test("a later explicit attempt gets a new identity when a missed accepted attempt returns to pending", async () => {
  const saved = storage();
  const bodies: { clientMessageId: string }[] = [];
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (_path, init) => {
      bodies.push(JSON.parse(String(init?.body)));
      throw new Error("lost acceptance");
    },
  );
  const commands = new DeviceRecoveryCommands(api, saved);
  await assert.rejects(commands.continue(recovery, desktop));
  const returned = {
    ...recovery,
    submissionId: "accepted-before-reload",
    updatedAt: "2026-10-16T00:01:00Z",
  };
  assert.equal(commands.hasPending(returned), false);
  await assert.rejects(commands.continue(returned, desktop));
  assert.notEqual(bodies[0].clientMessageId, bodies[1].clientMessageId);
  api.close();
});

test("a committed Continue with a failed workflow signal keeps the same command through running and reload", async () => {
  const saved = storage();
  const bodies: unknown[] = [];
  const running: DeviceRecovery = {
    ...recovery,
    status: "running",
    submissionId: "committed-before-signal",
  };
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (_path, init) => {
      bodies.push(JSON.parse(String(init?.body)));
      if (bodies.length === 1)
        return Response.json(
          { error: "Workflow signal unavailable" },
          { status: 503 },
        );
      return Response.json({
        recovery: running,
        messageId: "continue-1",
        submissionId: running.submissionId,
      });
    },
  );
  await assert.rejects(
    new DeviceRecoveryCommands(api, saved).continue(recovery, desktop),
  );
  const reopened = new DeviceRecoveryCommands(api, saved);
  assert.equal(reopened.hasPending(running), true);
  assert.equal(recoveryAvailability(running, desktop).canContinue, false);
  assert.equal(
    recoveryAvailability(
      running,
      desktop,
      Date.now(),
      reopened.hasPending(running),
    ).canContinue,
    true,
  );
  await assert.rejects(
    reopened.continue(running, { ...desktop, deviceId: "other-mac" }),
  );
  assert.equal(bodies.length, 1, "Another device cannot replay the admission");
  await reopened.continue(running, desktop);
  assert.deepEqual(bodies[1], bodies[0]);
  assert.equal(reopened.hasPending(running), false);
  await assert.rejects(reopened.continue(running, desktop));
  assert.equal(
    bodies.length,
    2,
    "Acknowledged running work cannot be submitted again",
  );
  api.close();
});

test("an older tab's delayed receipt cannot erase a newer uncertain Continue", async () => {
  const saved = storage();
  const bodies: { clientMessageId: string }[] = [];
  let releaseFirst!: (response: Response) => void;
  let firstStarted!: () => void;
  const started = new Promise<void>((resolve) => {
    firstStarted = resolve;
  });
  const firstResponse = new Promise<Response>((resolve) => {
    releaseFirst = resolve;
  });
  const endedFirst: DeviceRecovery = {
    ...recovery,
    submissionId: "first-attempt",
    updatedAt: "2026-10-16T00:01:00Z",
  };
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (_path, init) => {
      bodies.push(JSON.parse(String(init?.body)));
      if (bodies.length === 1) {
        firstStarted();
        return firstResponse;
      }
      if (bodies.length === 2) throw new Error("second acceptance lost");
      return Response.json({
        recovery: {
          ...endedFirst,
          status: "running",
          submissionId: "second-attempt",
        },
        messageId: "second-message",
        submissionId: "second-attempt",
      });
    },
  );
  const firstTab = new DeviceRecoveryCommands(api, saved);
  const secondTab = new DeviceRecoveryCommands(api, saved);
  const lateReceipt = firstTab.continue(recovery, desktop);
  await started;
  assert.equal(secondTab.hasPending(endedFirst), false);
  await assert.rejects(secondTab.continue(endedFirst, desktop));
  assert.notEqual(bodies[0].clientMessageId, bodies[1].clientMessageId);
  releaseFirst(
    Response.json({
      recovery: {
        ...recovery,
        status: "running",
        submissionId: "first-attempt",
      },
      messageId: "first-message",
      submissionId: "first-attempt",
    }),
  );
  await lateReceipt;
  assert.equal(secondTab.hasPending(endedFirst), true);
  await secondTab.continue(endedFirst, desktop);
  assert.deepEqual(bodies[2], bodies[1]);
  assert.equal(secondTab.hasPending(endedFirst), false);
  api.close();
});

test("only a strictly newer server snapshot can retire an uncertain attempt", async () => {
  const source: DeviceRecovery = {
    ...recovery,
    submissionId: "earlier-attempt",
    updatedAt: "2026-10-16T00:02:00Z",
  };
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async () => {
      throw new Error("lost response");
    },
  );
  const commands = new DeviceRecoveryCommands(api, storage());
  await assert.rejects(commands.continue(source, desktop));
  for (const updatedAt of [
    undefined,
    "invalid",
    "2026-10-16T00:01:00Z",
    source.updatedAt,
  ]) {
    for (const status of [
      "pending",
      "completed",
      "cancelled",
      "expired",
      "failed",
    ] as const) {
      assert.equal(
        commands.hasPending({
          ...source,
          status,
          submissionId: "different-attempt",
          updatedAt,
        }),
        true,
      );
    }
  }
  const newer = { ...source, updatedAt: "2026-10-16T00:03:00Z" };
  assert.equal(
    commands.hasPending(newer),
    true,
    "An unchanged pending attempt is not a receipt",
  );
  assert.equal(
    commands.hasPending({ ...newer, submissionId: "finished-latest-attempt" }),
    false,
    "Newer server state retires the attempt without consulting the local command clock",
  );
  const legacyCommands = new DeviceRecoveryCommands(api, storage());
  await assert.rejects(
    legacyCommands.continue({ ...source, updatedAt: undefined }, desktop),
  );
  assert.equal(
    legacyCommands.hasPending({ ...newer, status: "completed" }),
    true,
    "A command without its source server version remains uncertain",
  );
  api.close();
});

test("a terminal result retires an unacknowledged Continue", async () => {
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async () => {
      throw new Error("lost response");
    },
  );
  const commands = new DeviceRecoveryCommands(api, storage());
  await assert.rejects(commands.continue(recovery, desktop));
  assert.equal(
    commands.hasPending({
      ...recovery,
      status: "completed",
      submissionId: "finished",
      updatedAt: "2026-10-16T00:01:00Z",
    }),
    false,
  );
  api.close();
});

test("a request that left the list retires an unacknowledged Continue", async () => {
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async () => {
      throw new Error("lost response");
    },
  );
  const commands = new DeviceRecoveryCommands(api, storage());
  await assert.rejects(commands.continue(recovery, desktop));
  assert.equal(commands.hasPending(recovery), true);
  assert.equal(commands.forget(recovery.id), true);
  assert.equal(commands.hasPending(recovery), false);
  assert.equal(commands.forget(recovery.id), false);
  api.close();
});

test("account isolation, cancellation and sign-out discard only the owning account's retry", async () => {
  const saved = storage();
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (path) => {
      if (String(path).endsWith("/cancel"))
        return Response.json({
          recovery: { ...recovery, status: "cancelled" },
        });
      throw new Error("offline");
    },
  );
  const alice = new DeviceRecoveryCommands(api, saved);
  const bob = new DeviceRecoveryCommands(
    new ImpoClient("bob", async () => "token"),
    saved,
  );
  await assert.rejects(alice.continue(recovery, desktop));
  assert.equal(bob.hasPending(recovery), false);
  assert.equal((await alice.cancel(recovery)).status, "cancelled");
  assert.equal(alice.hasPending(recovery), false);
  await assert.rejects(alice.continue(recovery, desktop));
  saved.setItem("impo:draft:bob:main", "keep");
  clearAccountStorage("alice", saved);
  assert.equal(alice.hasPending(recovery), false);
  assert.equal(saved.getItem("impo:draft:bob:main"), "keep");
  api.close();
});

test("a browser or a closed account cannot submit a continuation", async () => {
  let requests = 0;
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async () => {
      requests++;
      return Response.json({});
    },
  );
  const commands = new DeviceRecoveryCommands(api, storage());
  await assert.rejects(commands.continue(recovery));
  await assert.rejects(
    commands.continue(recovery, { ...desktop, deviceId: "wrong" }),
  );
  api.close();
  await assert.rejects(commands.continue(recovery, desktop));
  assert.equal(requests, 0);
});

test("continued submissions use existing streaming and history without a synthetic message", async () => {
  const requests: string[] = [];
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (path) => {
      requests.push(String(path));
      if (String(path).endsWith("/stream"))
        return new Response(
          'data: {"type":"start","messageId":"reply"}\n\ndata: {"type":"finish"}\n\ndata: [DONE]\n\n',
          { headers: { "Content-Type": "text/event-stream" } },
        );
      return Response.json({
        conversationId: "main-alice",
        messages: [],
        activeSubmissions: [],
        hasMore: false,
        nextBeforeSequence: 0,
        nextAfterSequence: 0,
      });
    },
  );
  const controller = new ConversationController(api, "/conversation", () => {});
  controller.resumeSubmission("continued-submission");
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.ok(
    requests.includes("/api/v1/submissions/continued-submission/stream"),
  );
  assert.ok(requests.some((path) => path.startsWith("/api/v1/conversation?")));
  assert.equal(
    controller.state.messages.filter((message) => message.role === "user")
      .length,
    0,
  );
  controller.close();
  api.close();
});
