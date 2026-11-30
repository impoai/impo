import assert from "node:assert/strict";
import { test } from "node:test";
import {
  modelChoicePatch,
  modelFooter,
  modelSummary,
  selectedPowerModel,
  type ModelCatalog,
} from "../src/models";

const models: ModelCatalog = {
  power: [
    { id: "sonnet", name: "Claude Sonnet", maker: "anthropic" },
    { id: "sol", name: "GPT Sol", maker: "openai" },
  ],
  catalog: [
    { id: "sonnet", name: "Claude Sonnet", maker: "anthropic" },
    { id: "sol", name: "GPT Sol", maker: "openai" },
    { id: "other", name: "Another model", maker: "unknown" },
  ],
};

test("Power uses the server's first choice as default; the saved choice waits in Balanced", () => {
  assert.equal(selectedPowerModel({ model: null }, models), "sonnet");
  assert.equal(selectedPowerModel({}, models), "sonnet");
  assert.equal(selectedPowerModel({ model: "sol" }, models), "sol");
  assert.equal(
    modelSummary({ mode: "Balanced", model: "sol" }, models),
    "Balanced",
  );
  assert.equal(
    modelSummary({ mode: "Power", model: null }, models),
    "Power · Claude Sonnet",
  );
  assert.equal(
    modelSummary({ mode: "Power", model: "other" }, models),
    "Power · Another model",
  );
  assert.equal(modelSummary({ mode: "Power", model: "gone" }, models), "Power");
  assert.equal(modelSummary({ mode: "Power" }), "Power");
});

test("The default clears the override; Debug applies mode and model together", () => {
  assert.deepEqual(modelChoicePatch("sonnet", models), { model: null });
  assert.deepEqual(modelChoicePatch("sol", models), { model: "sol" });
  assert.deepEqual(modelChoicePatch("other", models, true), {
    mode: "Power",
    model: "other",
  });
  assert.deepEqual(modelChoicePatch("sonnet", models, true), {
    mode: "Power",
    model: "sonnet",
  });
  assert.throws(() => modelChoicePatch("other", models), /no longer available/);
  assert.throws(
    () => modelChoicePatch("unlisted", models, true),
    /no longer available/,
  );
});

test("An empty catalog has no invented model and the footer names the active owner", () => {
  assert.equal(selectedPowerModel({}, { power: [], catalog: [] }), undefined);
  assert.throws(() => modelChoicePatch("sonnet", { power: [], catalog: [] }));
  assert.equal(
    modelFooter(),
    "Applies to the next reply and Moments post on all your devices. Work already running keeps its model.",
  );
  assert.equal(
    modelFooter("The Smiths"),
    "Applies to the next reply and Moments post for everyone in The Smiths. Work already running keeps its model.",
  );
});
