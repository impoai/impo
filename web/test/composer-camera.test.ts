import test from "node:test";
import assert from "node:assert/strict";
import { cameraProblem, photoFileName } from "../src/camera.ts";

const named = (name: string) => Object.assign(new Error(name), { name });

test("a refused camera explains where to allow it, on Desktop and in a browser", () => {
  const desktop = cameraProblem(named("NotAllowedError"), true);
  assert.equal(desktop.title, "Camera access is off");
  assert.match(desktop.description, /Privacy & Security → Camera/);
  assert.equal(desktop.retry, false);
  assert.match(cameraProblem(named("NotAllowedError"), false).description, /site-permission/);
});

test("missing, busy and unknown cameras can be tried again", () => {
  assert.equal(cameraProblem(named("NotFoundError"), false).title, "No camera found");
  assert.equal(cameraProblem(named("NotReadableError"), false).title, "The camera is busy");
  assert.equal(cameraProblem(new Error("boom"), false).title, "The camera couldn’t start");
  assert.equal(cameraProblem({ name: "OverconstrainedError" }, false).retry, true);
  assert.equal(cameraProblem(undefined, false).retry, true);
});

test("a photo is named by its local time", () => {
  assert.equal(photoFileName(new Date(2026, 9, 5, 4, 3, 2)), "Photo 2026-10-05 04.03.02.jpg");
});
