import assert from "node:assert/strict";
import test from "node:test";
import { QueryObserver } from "@tanstack/react-query";
import { ApiError, ImpoClient } from "../src/api/client";
import { OwnerQueries, profileGateState } from "../src/owner-queries";

test("returning to a space retains its lists and marks them for a background read", (t) => {
  const account = new OwnerQueries();
  const otherAccount = new OwnerQueries();
  t.after(() => {
    account.clear();
    otherAccount.clear();
  });
  const group = account.forOwner("Group-A");
  for (const key of [["/tasks", "pages"], ["/scheduled-tasks"], ["/gadgets"], ["feed"]]) {
    group.setQueryData(key, ["Group A row"]);
    account.forOwner().setQueryData(key, ["Personal row"]);
    account.suspend(group);
    assert.equal(account.forOwner("group-a"), group);
    assert.deepEqual(group.getQueryData(key), ["Group A row"]);
    assert.equal(group.getQueryState(key)?.isInvalidated, true);
    assert.deepEqual(account.forOwner().getQueryData(key), ["Personal row"]);
    assert.equal(account.forOwner("Group-B").getQueryData(key), undefined);
    assert.equal(otherAccount.forOwner("Group-A").getQueryData(key), undefined);
  }
});

test("switching between automatic Pro and a model picker refreshes profiles across spaces", async (t) => {
  const queries = new OwnerQueries();
  t.after(() => queries.clear());
  const caches = [queries.account, queries.forOwner(), queries.forOwner("group")];
  for (const cache of caches) {
    cache.setQueryData(["/profile"], { mode: "Power", model: null });
    cache.setQueryData(["personal-profile"], { mode: "Balanced" });
    cache.setQueryData(["/tasks"], []);
  }
  await queries.refreshModelPreferences(new AbortController().signal);
  for (const cache of caches) {
    assert.equal(cache.getQueryState(["/profile"])?.isInvalidated, true);
    assert.equal(cache.getQueryState(["personal-profile"])?.isInvalidated, true);
    assert.equal(cache.getQueryState(["/tasks"])?.isInvalidated, false);
  }
});

test("membership loss and sign-out drop the corresponding caches", () => {
  const account = new OwnerQueries();
  const personal = account.forOwner();
  const leaving = account.forOwner("Leaving");
  const staying = account.forOwner("Staying");
  const key = ["family", "code", "leaving"];
  leaving.setQueryData(key, { value: "ABCD-EF23" });
  staying.setQueryData(["feed"], ["Staying row"]);
  personal.setQueryData(["/profile"], { onboarded: true });

  account.retainGroups(["STAYING"]);
  assert.equal(leaving.getQueryData(key), undefined);
  assert.notEqual(account.forOwner("Leaving"), leaving);
  assert.deepEqual(staying.getQueryData(["feed"]), ["Staying row"]);
  assert.deepEqual(personal.getQueryData(["/profile"]), { onboarded: true });
  account.clear();
  assert.equal(staying.getQueryData(["feed"]), undefined);
  assert.equal(personal.getQueryData(["/profile"]), undefined);
});

test("a failed profile refresh keeps the shell until the session is refused", () => {
  const offline = new ApiError("Offline");
  const retryLater = new ApiError("Retry later", 503);
  assert.equal(profileGateState(true, true, offline), "profile");
  assert.equal(profileGateState(false, true, retryLater), "kept");
  assert.equal(profileGateState(false, false, retryLater), "opening");
  assert.equal(profileGateState(true, true, new ApiError("Sign in", 401)), "refused");
  assert.equal(profileGateState(false, true, new ApiError("Group unavailable", 403)), "kept");
});

test("a deleted account is refused like an ended sign-in, also with a profile on the device", () => {
  const deleted = new ApiError("This account has been deleted.", 410, "account_deleted", false);
  assert.equal(profileGateState(true, true, deleted), "refused");
  assert.equal(profileGateState(false, true, deleted), "refused");
  assert.equal(profileGateState(false, false, deleted), "refused");
  assert.equal(profileGateState(true, true, new ApiError("Gone", 410, "task_deleted", false)), "profile");
});

test("a missing cached token gets a refresh before the profile is refused", async () => {
  const attempts: boolean[] = [];
  const api = new ImpoClient("person", async (refresh) => {
    attempts.push(refresh);
    return refresh ? "fresh-token" : null;
  }, async (_path, init) => {
    assert.equal(new Headers(init?.headers).get("Authorization"), "Bearer fresh-token");
    return Response.json({ onboarded: true });
  });
  assert.deepEqual(await api.get("/profile"), { onboarded: true });
  assert.deepEqual(attempts, [false, true]);
});

test("account membership reads survive space switches and owner data stays isolated", (t) => {
  const queries = new OwnerQueries();
  t.after(() => queries.clear());
  const cedar = queries.forOwner("cedar");
  const elm = queries.forOwner("elm");
  const contexts = ["family", "contexts"];
  const invites = ["family-invites"];
  const profile = ["/profile"];
  const recoveries = ["/device-recoveries"];
  for (const key of [contexts, invites]) queries.account.setQueryData(key, ["account"]);
  for (const key of [profile, recoveries]) {
    cedar.setQueryData(key, ["cedar"]);
    elm.setQueryData(key, ["elm"]);
  }
  queries.suspend(cedar);
  for (const key of [contexts, invites]) {
    assert.equal(queries.account.getQueryState(key)?.isInvalidated, false);
    assert.equal(elm.getQueryData(key), undefined);
  }
  for (const key of [profile, recoveries]) {
    assert.equal(cedar.getQueryState(key)?.isInvalidated, false);
    assert.deepEqual(elm.getQueryData(key), ["elm"]);
  }
});

test("the open space shares one gadget read and a 503 waits for a new refresh", async (t) => {
  const queries = new OwnerQueries();
  t.after(() => queries.clear());
  const group = queries.forOwner("cedar");
  let calls = 0;
  let unavailable = true;
  const options = {
    queryKey: ["/gadgets"],
    queryFn: async () => {
      calls++;
      if (unavailable) throw new ApiError("Try again", 503);
      return ["Cedar gadget"];
    },
  };
  const refresh = new QueryObserver(group, options);
  const reader = new QueryObserver(group, { ...options, enabled: false });
  const closeRefresh = refresh.subscribe(() => {});
  const closeReader = reader.subscribe(() => {});
  t.after(closeRefresh);
  t.after(closeReader);
  await refresh.refetch({ cancelRefetch: false });
  assert.equal(calls, 1);
  assert.equal(reader.getCurrentResult().failureCount, 1);
  assert.equal(reader.getCurrentResult().isError, true);

  closeRefresh();
  queries.suspend(group);
  unavailable = false;
  const reopened = new QueryObserver(group, options);
  t.after(reopened.subscribe(() => {}));
  await reopened.refetch({ cancelRefetch: false });
  assert.equal(calls, 2);
  assert.deepEqual(reader.getCurrentResult().data, ["Cedar gadget"]);
});
