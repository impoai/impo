import assert from "node:assert/strict";
import test from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ReactMarkdown from "react-markdown";
import { JSDOM } from "jsdom";
import type { DriveItem, DriveVersion } from "../src/api/drive";
import { driveLinkChoices, driveLinksInMessage, driveLinkTarget, parseDriveLink } from "../src/drive-link";
import { markdownURL, remarkReplyParts, replyLinksAsLabels } from "../src/reply-parts";

const itemId = "20dc4ac9-086a-8d46-ab42-52a81800df8b";
const folderId = "f2455c18-5f5b-47e6-9cfc-b2b34c860561";
const oldId = "93c530d8-95f7-48e7-8c3e-c395ab43c03c";
const currentId = "262939fe-0d0d-41fa-a0d9-fca5b7becea4";
const address = "ai.impo://files/" + itemId;
const olderAddress = address + "?v=" + oldId;

test("the message menu lists each rendered file item once", () => {
  const doc = new JSDOM(`<article><a data-drive-link="${address}"><strong>Story.md</strong></a>
    <a data-drive-link="${olderAddress}">Older story</a>
    <a data-drive-link="ai.impo://files/${folderId}">Folder</a>
    <a data-drive-link="ai.impo://files/bad">Invalid</a></article>`).window.document;
  assert.deepEqual(driveLinksInMessage(doc.querySelector("article")!), [
    { link: { itemId }, label: "Story.md" }, { link: { itemId: folderId }, label: "Folder" },
  ]);
});

test("the reply menu has one Files choice per item with no three-link cap", () => {
  const items = [itemId, folderId, oldId, currentId];
  const links = items.map((id, index) => ({ address: "ai.impo://files/" + id, label: " File " + index + " " }));
  links.splice(1, 0, { address: olderAddress, label: "Alternate version" });
  links.push({ address: "https://example.com", label: "External" });
  assert.deepEqual(driveLinkChoices(links), items.map((itemId, index) => ({ link: { itemId }, label: "File " + index })));
});

test("Files reply links parse an item and an optional version", () => {
  assert.deepEqual(parseDriveLink(address), { itemId });
  assert.deepEqual(parseDriveLink(olderAddress), { itemId, versionId: oldId });
  assert.deepEqual(parseDriveLink("  AI.IMPO://FILES/" + itemId.toUpperCase() + "?v=" + oldId.toUpperCase()), {
    itemId, versionId: oldId,
  });
  for (const invalid of [
    "ai.impo://files/not-an-id", address + "/extra", address + "#other", address + "?v=",
    olderAddress + "&v=" + currentId, address + "?owner=" + folderId, address + "?v=" + oldId + "%0A",
    "https://files/" + itemId, "ai.impo://someone@files/" + itemId, undefined,
  ]) assert.equal(parseDriveLink(invalid), undefined, String(invalid));
});

test("Files reply links route folders, current files, and historical versions", () => {
  const current: DriveVersion = {
    id: currentId, number: 2, baseVersionId: oldId, fileId: "upload_" + currentId, name: "Story.md",
    mediaType: "text/markdown", sizeBytes: 42, sha256: "", author: null, requestedBy: null, impo: true, createdAt: "",
  };
  const older: DriveVersion = { ...current, id: oldId, number: 1, baseVersionId: null, fileId: "upload_" + oldId, name: "Draft.md" };
  const file: DriveItem = {
    id: itemId, parentId: folderId, name: "Renamed.md", kind: "file", source: "impo", sourceMessageId: null,
    createdAt: "", updatedAt: "", createdBy: null, canHide: true, currentVersion: current,
  };
  const folder: DriveItem = { ...file, id: folderId, kind: "folder", parentId: null, currentVersion: undefined };
  const currentLink = { itemId };
  const olderLink = { itemId, versionId: oldId };
  const currentTarget = driveLinkTarget(currentLink, file, [], false);
  assert.equal(currentTarget?.kind === "document" && currentTarget.file.name, "Renamed.md");
  assert.equal(driveLinkTarget(olderLink, file, [], false), undefined);
  const olderTarget = driveLinkTarget(olderLink, file, [older], false);
  assert.equal(olderTarget?.kind === "document" && olderTarget.file.fileId, older.fileId);
  assert.equal(olderTarget?.kind === "document" && olderTarget.file.name, "Draft.md");
  assert.deepEqual(driveLinkTarget({ itemId: folderId }, folder, [], false), { kind: "folder", path: "/files/" + folderId });
  assert.deepEqual(driveLinkTarget(olderLink, file, [], true), { kind: "folder", path: "/files/" + folderId + "?item=" + itemId });
  assert.deepEqual(driveLinkTarget({ itemId: folderId }, folder, [], true), { kind: "folder", path: "/files?item=" + folderId });
  assert.equal(driveLinkTarget({ itemId: folderId, versionId: oldId }, folder, [], false), undefined);
  assert.equal(driveLinkTarget(olderLink, folder, [], false), undefined);
});

test("Files reply links survive Markdown rendering and copy as their labels", () => {
  assert.equal(markdownURL(olderAddress), olderAddress);
  assert.equal(markdownURL("ai.impo://files/unknown"), "");
  const link = "[Story.md, version 1](" + olderAddress + ")";
  const code = "`" + link + "`";
  assert.equal(replyLinksAsLabels("Open " + link + " when ready."), "Open Story.md, version 1 when ready.");
  assert.equal(replyLinksAsLabels(code), code);
  const html = renderToStaticMarkup(createElement(ReactMarkdown, {
    remarkPlugins: [remarkReplyParts],
    urlTransform: markdownURL,
    children: "Open " + link + " or " + code,
  }));
  assert.equal(html.split('data-drive-link="true"').length, 2);
  assert.ok(html.includes('href="' + olderAddress + '"'));
});
