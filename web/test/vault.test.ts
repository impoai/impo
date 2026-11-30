import test from "node:test";
import assert from "node:assert/strict";
import {
  emptyVaultForm,
  vaultDetail,
  vaultFormReady,
  vaultRequest,
  vaultLoginFor,
  signInMessage,
} from "../src/vault";

test("a login needs a name, a password and one website", () => {
  const form = emptyVaultForm();
  assert.equal(vaultFormReady(form), false);
  assert.equal(
    vaultFormReady({ ...form, name: "Chase", password: "p", websites: [" "] }),
    false,
  );
  assert.equal(
    vaultFormReady({ ...form, name: " ", password: "p", websites: ["a.com"] }),
    false,
  );
  assert.equal(
    vaultFormReady({ ...form, name: "Chase", password: "p", websites: ["", "chase.com"] }),
    true,
  );
});

test("create sends the password and trimmed, unique websites", () => {
  assert.deepEqual(
    vaultRequest({
      name: " Chase ",
      username: "me@example.com",
      password: " secret ",
      websites: ["chase.com", " ", " chase.com "],
    }),
    {
      name: "Chase",
      username: "me@example.com",
      password: " secret ",
      websites: ["chase.com"],
    },
  );
});

test("an edit keeps the saved password unless it changed", () => {
  const form = { name: "Chase", username: "", password: "old", websites: ["chase.com"] };
  assert.equal("password" in vaultRequest(form, { password: "old" }), false);
  assert.equal(vaultRequest({ ...form, password: "new" }, { password: "old" }).password, "new");
});

test("the list line shows username and first website", () => {
  const login = { id: "1", name: "Chase", username: "", websites: ["chase.com", "b.com"], updatedAt: "" };
  assert.equal(vaultDetail(login), "chase.com");
  assert.equal(vaultDetail({ ...login, username: "me" }), "me · chase.com");
});

test("a sign-in form updates the login that covers the website", () => {
  const login = (id: string, websites: string[]) => ({ id, name: id, username: "", websites, updatedAt: "" });
  const logins = [login("a", ["example.com"]), login("b", ["x.com"])];
  assert.equal(vaultLoginFor(logins, "x.com")?.id, "b");
  assert.equal(vaultLoginFor(logins, "accounts.example.com")?.id, "a");
  assert.equal(vaultLoginFor(logins, "notx.com"), undefined);
  assert.equal(signInMessage("x.com"), "I saved my login for x.com. Please sign in.");
});
