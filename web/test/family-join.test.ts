import test from "node:test";
import assert from "node:assert/strict";
import { ApiError } from "../src/api/client.ts";
import {
  checkCode,
  codeFieldText,
  codeIn,
  copiedInvite,
  inLine,
  inviteCodeIn,
  joinFromAddress,
  joinMessage,
  names,
  normalizedCode,
  pastedCode,
} from "../src/family-join.ts";

// contracts/family-everyday.md, Invite codes and Invite links: the parts a client decides; the same cases as iOS.

const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

test("codes are 8 letters of the alphabet, shown as XXXX-XXXX", () => {
  assert.equal(normalizedCode("abcd ef23"), "ABCD-EF23");
  assert.equal(normalizedCode(" ABCDEF23 "), "ABCD-EF23");
  assert.equal(normalizedCode("ABCD-EF2"), undefined);
  // I, L, O, 0 and 1 are not in the alphabet.
  assert.equal(normalizedCode("ABCD-EFI3"), undefined);
  assert.equal(codeFieldText("abcdef23xyz"), "ABCD-EF23");
  assert.equal(codeFieldText("ab"), "AB");
  assert.equal(codeFieldText("abcd-"), "ABCD");
  assert.equal(codeIn("Mei invited you. Your code: kmtq-7h2c (expires Friday)"), "KMTQ-7H2C");
  assert.equal(codeIn("nothing here"), undefined);
});

test("a group invite link gives the code back", () => {
  assert.equal(inviteCodeIn("https://impo.ai/join/kmtq-7h2c"), "KMTQ-7H2C");
  assert.equal(inviteCodeIn("https://www.impo.ai/join/KMTQ7H2C"), "KMTQ-7H2C");
  assert.equal(inviteCodeIn("http://impo.ai/join/KMTQ-7H2C"), undefined);
  assert.equal(inviteCodeIn("https://evil.example/join/KMTQ-7H2C"), undefined);
  assert.equal(inviteCodeIn("https://impo.ai/join/KMTQ-7H2C/more"), undefined);
  assert.equal(inviteCodeIn("not a url"), undefined);
});

test("a copied invite is a link, or Impo next to a code in capitals; ordinary words never are", () => {
  const message = "Mei invited you to join “The Lins” on Impo.\n\nTap to join: https://impo.ai/join/KMTQ-7H2C";
  assert.equal(copiedInvite(message), "KMTQ-7H2C");
  assert.equal(copiedInvite("Impo invite code KMTQ-7H2C"), "KMTQ-7H2C");
  assert.equal(copiedInvite("BACKPACK"), undefined);
  assert.equal(copiedInvite("code KMTQ-7H2C"), undefined, "no Impo, no link");
  // Paste takes any code-shaped run once nothing looks like an invite.
  assert.equal(pastedCode("my code kmtq 7h2c"), "KMTQ-7H2C");
  assert.equal(pastedCode("hello"), undefined);
});

test("an app address from the invite page opens the join with its code, and the code leaves the address", () => {
  assert.deepEqual(joinFromAddress("https://impo.ai/app?join=abcd-ef23"), { code: "ABCD-EF23", address: "/app" });
  assert.deepEqual(joinFromAddress("https://impo.ai/app/chat?x=1&join=ABCDEF23#top"), {
    code: "ABCD-EF23",
    address: "/app/chat?x=1#top",
  });
  assert.deepEqual(joinFromAddress("https://impo.ai/app?join=<script>"), { code: undefined, address: "/app" }, "a malformed code is dropped");
  assert.equal(joinFromAddress("https://impo.ai/app?x=1"), undefined);
});

test("checking a code sends no account or token", async () => {
  let headers = new Headers();
  let url = "";
  let credentials: RequestCredentials | undefined;
  const invite = {
    family: { name: "The Lins", people: [{ name: "Mei", imageUrl: null }] },
    from: { userId: "u_Mei", name: "Mei", imageUrl: null, self: false },
    expiresAt: "",
  };
  const found = await checkCode("KMTQ-7H2C", async (input, init = {}) => {
    url = String(input);
    headers = new Headers(init.headers);
    credentials = init.credentials;
    return json(200, { invite });
  });
  assert.equal(url, "/api/v1/family/codes/check");
  assert.equal(headers.get("Authorization"), null);
  assert.equal(headers.get("Impo-Owner"), null);
  assert.equal(credentials, "omit");
  assert.deepEqual(found, invite);
  await assert.rejects(
    checkCode("KMTQ-7H2C", async () => json(410, { error: { code: "code_expired", message: "Expired" } })),
    (error: unknown) => error instanceof ApiError && error.code === "code_expired",
  );
});

test("join errors read by their code, as on iOS", () => {
  const error = (code: string, status = 409) => new ApiError("server text", status, code);
  assert.match(joinMessage(error("code_expired", 410)), /Ask the person who invited you/);
  assert.match(joinMessage(error("code_not_found", 404)), /doesn't match an invite/);
  assert.match(joinMessage(error("rate_limited", 429)), /Wait a few minutes/);
  assert.equal(joinMessage(error("something_new")), "server text");
  assert.match(joinMessage(new ApiError("offline")), /connection/);
});

test("names read plainly", () => {
  assert.equal(names(["Mei"]), "Mei");
  assert.equal(names(["Mei", "David"]), "Mei and David");
  assert.equal(names(["Mei", "Lin", "David"]), "Mei, Lin, and David");
  assert.equal(inLine(["Mei", "David"], "The Lins"), "Mei and David are in The Lins.");
  assert.equal(inLine(["Mei"], "The Lins"), "Mei is in The Lins.");
  assert.equal(inLine([], "The Lins"), "");
});

test("a full group names the group and owner", () => {
  const error = new ApiError("Group full", 409, "member_limit");
  assert.equal(joinMessage(error, {
    family: { name: "The Lins", people: [] },
    from: { userId: "u_Mei", name: "Mei", imageUrl: null, self: false },
    expiresAt: "2026-12-10T12:00:00Z",
  }), "The Lins is full. Ask Mei to make room.");
});
