import assert from "node:assert/strict";
import { test } from "node:test";
import { productName, productNameLanguage } from "../../contracts/product-name";

test("Chinese browsers name the product 应诺, in the script of the language", () => {
  assert.equal(productName(["zh-CN"]), "应诺");
  assert.equal(productName(["zh"]), "应诺");
  assert.equal(productName(["zh-Hans-HK"]), "应诺");
  assert.equal(productName(["zh-TW"]), "應諾");
  assert.equal(productName(["zh-HK"]), "應諾");
  assert.equal(productName(["zh-Hant"]), "應諾");
});

test("only the first language counts, and anything else stays Impo", () => {
  assert.equal(productName(["en-US", "zh-CN"]), "Impo");
  assert.equal(productName(["ja-JP"]), "Impo");
  assert.equal(productName([]), "Impo");
  assert.equal(productName(["not a tag"]), "Impo");
});

test("only a Chinese name is marked Chinese, so the Latin wordmark keeps its tight spacing", () => {
  assert.equal(productNameLanguage("Impo"), undefined);
  assert.equal(productNameLanguage("应诺"), "zh");
  assert.equal(productNameLanguage("應諾"), "zh");
});
