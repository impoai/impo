import assert from "node:assert/strict";
import test from "node:test";
import { circleName, sceneName, sceneOfPicture, scenePicture, sceneSections, usesSceneName } from "../src/circle-scenes";

test("every scene is read back from its own picture", () => {
  const scenes = sceneSections.flatMap((section) => [...section.scenes]);
  assert.equal(scenes.length, 14);
  for (const scene of scenes) assert.equal(sceneOfPicture(scenePicture(scene)), scene);
  assert.equal(scenePicture("blank"), null);
  assert.equal(sceneOfPicture(null), undefined);
  assert.equal(sceneOfPicture({ sticker: "noto/1f3e0", background: "blue" }), undefined);
  assert.equal(sceneOfPicture({ sticker: "noto/1f3e0", background: "orange", photo: "/9j/2Q==" }), undefined);
});

test("an empty name takes the name of the scene and a typed name stays", () => {
  assert.equal(usesSceneName({ scene: "trip", typedName: "  " }), true);
  assert.equal(circleName({ scene: "trip", typedName: "  " }), sceneName("trip"));
  assert.equal(circleName({ scene: "couple", typedName: " Us " }), "Us");
  assert.equal(circleName({ scene: "couple", typedName: "x".repeat(61) }), undefined);
});
