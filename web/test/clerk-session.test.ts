import test from "node:test";
import assert from "node:assert/strict";
import {
  clerkRestoreDecision,
  keepPendingSignOut,
  matchesLogin,
  personalSessionToken,
  readKeptLogin,
  readPendingSignOut,
  writeKeptLogin,
  type PersonalSessionClerk,
} from "../src/clerk-session.ts";

test("offline sign-out survives a reload and fences only the captured Clerk session", () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => { values.set(key, value); },
    removeItem: (key: string) => { values.delete(key); },
  };
  const identity = { account: "user_a", sessionId: "sess_a" };
  const work = { ...identity, push: { installationId: "browser_a", registrationId: "registration_a" } };
  keepPendingSignOut(storage, work);
  writeKeptLogin(undefined, storage);
  assert.deepEqual(readPendingSignOut(storage, identity), work);
  assert.equal(readPendingSignOut(storage, { ...identity, sessionId: "sess_b" }), undefined);
  assert.equal(readPendingSignOut(storage, { ...identity, account: "user_b" }), undefined);
  keepPendingSignOut(storage, identity);
  assert.deepEqual(readPendingSignOut(storage, identity), identity);
  keepPendingSignOut(storage, identity, true);
  assert.equal(readPendingSignOut(storage, identity), undefined);
});

test("slow or failed Clerk restores keep the app until a verified sign-in or sign-out", () => {
  assert.equal(clerkRestoreDecision(false, "loading"), "keep");
  assert.equal(clerkRestoreDecision(true, "degraded"), "keep");
  assert.equal(clerkRestoreDecision(true, "error"), "keep");
  assert.equal(clerkRestoreDecision(true, "error", "user_a", "sess_a"), "keep");
  assert.equal(clerkRestoreDecision(true, "ready", "user_a", "sess_a"), "signed-in");
  assert.equal(clerkRestoreDecision(true, "ready"), "signed-out");
});

test("the kept login identifies one session and is forgotten on sign-out", () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => { values.set(key, value); },
    removeItem: (key: string) => { values.delete(key); },
  };
  const login = { account: "user_a", sessionId: "sess_a" };
  writeKeptLogin(login, storage);
  const kept = readKeptLogin(storage)!;
  assert.deepEqual(kept, login);
  assert.equal(matchesLogin(kept, login), true);
  assert.equal(matchesLogin(kept, { ...login, account: "user_b" }), false);
  assert.equal(matchesLogin(kept, { ...login, sessionId: "sess_b" }), false);
  writeKeptLogin(undefined, storage);
  assert.equal(readKeptLogin(storage), undefined);
});

/**
 * Clerk as the F12 experiment saw it: a token request for a session that names a deleted organization answers 404
 * `organization_not_found_or_unauthorized`, and setting the session to no organization makes the next one succeed.
 */
function fixture(organization: string | null) {
  const events: string[] = [];
  let release: (() => void) | undefined;
  const state = { organization, holdClear: false, clearFails: false };
  const clerk: PersonalSessionClerk = {
    get session() {
      return { id: "sess_a", lastActiveOrganizationId: state.organization };
    },
    async setActive(params) {
      events.push(`setActive ${params.session} organization=${params.organization}`);
      if (state.holdClear) await new Promise<void>((resolve) => (release = resolve));
      if (state.clearFails) throw new Error("network");
      state.organization = params.organization;
    },
  };
  const token = personalSessionToken(clerk, async ({ skipCache }) => {
    events.push(`getToken skipCache=${skipCache}`);
    if (state.organization) throw new Error("organization_not_found_or_unauthorized");
    return "jwt-without-organization";
  });
  return { events, state, token, release: () => release?.() };
}

test("a session naming an organization is set to none before its token", async () => {
  const clerk = fixture("org_dissolved");
  assert.equal(await clerk.token(true), "jwt-without-organization");
  assert.deepEqual(clerk.events, [
    "setActive sess_a organization=null",
    "getToken skipCache=true",
  ]);
});

test("a session without an organization is left alone", async () => {
  const clerk = fixture(null);
  assert.equal(await clerk.token(false), "jwt-without-organization");
  assert.deepEqual(clerk.events, ["getToken skipCache=false"]);
});

test("concurrent requests clear the organization once", async () => {
  const clerk = fixture("org_dissolved");
  clerk.state.holdClear = true;
  const first = clerk.token(false);
  const second = clerk.token(false);
  await new Promise((resolve) => setImmediate(resolve));
  clerk.release();
  assert.deepEqual(await Promise.all([first, second]), [
    "jwt-without-organization",
    "jwt-without-organization",
  ]);
  assert.deepEqual(clerk.events, [
    "setActive sess_a organization=null",
    "getToken skipCache=false",
    "getToken skipCache=false",
  ]);
});

test("a failed clear asks for no token, and the next request clears again", async () => {
  const clerk = fixture("org_dissolved");
  clerk.state.clearFails = true;
  await assert.rejects(clerk.token(false), /network/);
  assert.deepEqual(clerk.events, ["setActive sess_a organization=null"]);
  clerk.state.clearFails = false;
  assert.equal(await clerk.token(false), "jwt-without-organization");
  assert.deepEqual(clerk.events, [
    "setActive sess_a organization=null",
    "setActive sess_a organization=null",
    "getToken skipCache=false",
  ]);
});
