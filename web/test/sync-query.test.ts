import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import {
  QueryClient,
  QueryObserver,
  type QueryKey,
} from "@tanstack/react-query";
import {
  invalidateChangedQueries,
  membershipQueryKeys,
  NoticeBatch,
  queryKeysFor,
  refetchResources,
} from "../src/api/sync-logic";

const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
function deferred<T>() {
  let resolve!: (value: T) => void, reject!: (error: Error) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}
function fixture(t: TestContext) {
  const cache = new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 300_000,
        retry: false,
        refetchOnWindowFocus: false,
        refetchOnReconnect: false,
      },
    },
  });
  const account = new AbortController();
  const cleanups: Array<() => void> = [];
  const read = (key: QueryKey) => {
    const calls: Array<
      ReturnType<typeof deferred<number>> & { signal: AbortSignal }
    > = [];
    const observer = new QueryObserver(cache, {
      queryKey: key,
      queryFn: ({ signal }) => {
        const response = { ...deferred<number>(), signal };
        calls.push(response);
        // Deliberately ignore abort in this transport: the cache must still fence its late result.
        return response.promise;
      },
    });
    const close = observer.subscribe(() => {});
    cleanups.push(close);
    return { calls, observer, close };
  };
  t.after(() => {
    account.abort();
    cleanups.forEach((close) => close());
    cache.clear();
  });
  return {
    cache,
    account,
    read,
    change: (key: QueryKey = ["echo-session"]) =>
      invalidateChangedQueries(cache, key, account.signal),
  };
}

for (const obsolete of ["success", "error"] as const)
  test(`a notice replaces an initial read and fences its late ${obsolete}`, async (t) => {
    const f = fixture(t),
      key = ["echo-session", "one"],
      reader = f.read(key);
    assert.equal(reader.calls.length, 1);
    const changed = f.change();
    await settle();
    assert.equal(
      reader.calls.length,
      2,
      "a notice must start a read after the change, not reuse the first response",
    );
    assert.equal(reader.calls[0]!.signal.aborted, true);
    reader.calls[1]!.resolve(11);
    await changed;
    if (obsolete === "success") reader.calls[0]!.resolve(10);
    else reader.calls[0]!.reject(new Error("old request failed"));
    await settle();
    const result = reader.observer.getCurrentResult();
    assert.equal(result.data, 11);
    assert.equal(result.error, null);
    assert.equal(result.isStale, false);
    assert.equal(
      reader.calls.length,
      2,
      "no extra loop runs after both responses settle",
    );
  });

test("a burst of Rewind notices starts only one replacement and leaves unrelated keys alone", async (t) => {
  const f = fixture(t),
    reader = f.read(["echo-session", "one"]),
    unrelated = f.read(["/profile"]);
  const timers: Array<() => void> = [];
  let changed = Promise.resolve();
  const batch = new NoticeBatch(
    (refetch) => {
      changed = Promise.all(
        refetchResources(refetch).resources.flatMap((resource) =>
          queryKeysFor(resource).map((key) => f.change(key)),
        ),
      ).then(() => {});
    },
    250,
    (callback) => timers.push(callback),
    () => {},
  );
  for (let i = 0; i < 10; i++) batch.add(["rewind"]);
  assert.equal(timers.length, 1);
  timers.shift()!();
  await settle();
  assert.equal(reader.calls.length, 2);
  assert.equal(unrelated.calls.length, 1);
  assert.equal(unrelated.calls[0]!.signal.aborted, false);
  reader.calls[1]!.resolve(20);
  await changed;
  reader.calls[0]!.resolve(10);
  unrelated.calls[0]!.resolve(7);
  await settle();
  assert.equal(reader.observer.getCurrentResult().data, 20);
  assert.equal(reader.calls.length, 2);
  assert.equal(timers.length, 0);
  batch.close();
});

test("Group stream catch-up refreshes account membership only when a notice names it", () => {
  const runs: Array<() => void> = [];
  const reads: QueryKey[][] = [];
  const batch = new NoticeBatch(
    (refetch, named) => reads.push(membershipQueryKeys(refetch, named, true)),
    250,
    (run) => runs.push(run),
  );
  batch.add("all");
  runs.shift()!();
  assert.deepEqual(reads, [[["/notifications/settings"]]]);

  batch.add("all");
  batch.add(["family"]);
  runs.shift()!();
  assert.deepEqual(reads, [[["/notifications/settings"]], [["family", "contexts"], ["/notifications/settings"]]]);
  assert.deepEqual(membershipQueryKeys("all", new Set(), false), [
    ["family", "contexts"],
    ["family-invites"],
    ["/notifications/settings"],
  ]);
  batch.close();
});

test("a second notice during the replacement fences that response too", async (t) => {
  const f = fixture(t),
    reader = f.read(["echo-session", "one"]);
  const first = f.change();
  await settle();
  assert.equal(reader.calls.length, 2);
  const second = f.change();
  await settle();
  assert.equal(reader.calls.length, 3);
  assert.equal(reader.calls[1]!.signal.aborted, true);
  reader.calls[2]!.resolve(12);
  await Promise.all([first, second]);
  reader.calls[0]!.resolve(10);
  reader.calls[1]!.resolve(11);
  await settle();
  assert.equal(reader.observer.getCurrentResult().data, 12);
  assert.equal(reader.calls.length, 3);
});

test("account disposal prevents a queued invalidation from reading again or populating another account", async (t) => {
  const f = fixture(t),
    key = ["echo-session", "one"],
    reader = f.read(key);
  const changed = f.change();
  // App.tsx closes the account API, cancels its reads and clears its private cache.
  f.account.abort();
  void f.cache.cancelQueries();
  f.cache.clear();
  const next = fixture(t);
  next.cache.setQueryData(key, 100);
  await changed;
  reader.calls[0]!.resolve(10);
  await settle();
  assert.equal(reader.calls.length, 1);
  assert.equal(reader.calls[0]!.signal.aborted, true);
  assert.equal(f.cache.getQueryCache().getAll().length, 0);
  assert.equal(next.cache.getQueryData(key), 100);
});

test("cached active queries keep their data while refetching; inactive queries only become stale", async (t) => {
  const f = fixture(t),
    key = ["echo-session", "one"],
    hidden = ["echo-session", "hidden"];
  f.cache.setQueryData(key, 10);
  f.cache.setQueryData(hidden, 6);
  const reader = f.read(key);
  assert.equal(reader.calls.length, 0);
  const changed = f.change();
  await settle();
  assert.equal(reader.calls.length, 1);
  assert.equal(reader.observer.getCurrentResult().data, 10);
  assert.equal(reader.calls[0]!.signal.aborted, false);
  assert.equal(f.cache.getQueryState(hidden)?.isInvalidated, true);
  assert.equal(f.cache.getQueryState(hidden)?.fetchStatus, "idle");
  reader.calls[0]!.resolve(11);
  await changed;
  assert.equal(reader.observer.getCurrentResult().data, 11);
  assert.equal(f.cache.getQueryData(hidden), 6);
  const hiddenReader = f.read(hidden);
  assert.equal(
    hiddenReader.calls.length,
    1,
    "a hidden query fetches when shown again",
  );
  hiddenReader.calls[0]!.resolve(7);
  await settle();
  assert.equal(hiddenReader.observer.getCurrentResult().data, 7);
});

test("closing the only reader during cancellation does not start a background replacement", async (t) => {
  const f = fixture(t),
    key = ["echo-session", "one"],
    reader = f.read(key);
  const changed = f.change();
  reader.close();
  await changed;
  reader.calls[0]!.resolve(10);
  await settle();
  assert.equal(reader.calls.length, 1);
  assert.equal(f.cache.getQueryData(key), undefined);
  assert.equal(f.cache.getQueryState(key)?.isInvalidated, true);
});

test("a static query keeps its initial read instead of being cancelled without a replacement", async (t) => {
  const f = fixture(t),
    first = deferred<number>();
  let signal: AbortSignal | undefined,
    calls = 0;
  const observer = new QueryObserver(f.cache, {
    queryKey: ["echo-session", "static"],
    staleTime: "static",
    queryFn: (context) => {
      signal = context.signal;
      calls++;
      return first.promise;
    },
  });
  const close = observer.subscribe(() => {});
  t.after(close);
  const changed = f.change();
  await settle();
  assert.equal(calls, 1);
  assert.equal(
    signal?.aborted,
    false,
    "normal invalidation deliberately does not refetch static observers",
  );
  first.resolve(10);
  await changed;
  await settle();
  assert.equal(observer.getCurrentResult().data, 10);
});
