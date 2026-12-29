import assert from "node:assert/strict";
import test from "node:test";
import { renderToStaticMarkup } from "react-dom/server";
import type { SpaceChoice } from "../src/FamilyContext.tsx";
import { SpaceRowLines, spaceRowLabel } from "../src/SpaceRowLines.tsx";
import { BoostBadge, BoostedPicture } from "../src/BoostBadge.tsx";

const group = (extra: Partial<SpaceChoice>): SpaceChoice => ({
  owner: "f", title: "Climbing club", open: false, mark: { kind: "count", count: 3, text: "3" },
  message: { text: "See you at six", date: undefined }, ...extra,
} as SpaceChoice);

test("a muted Group row shows the muted icon and a grey count, and says so", () => {
  const html = renderToStaticMarkup(<SpaceRowLines choice={group({ muted: true })} />);
  assert.match(html, /data-testid="group.row.muted"/);
  assert.match(html, /data-testid="space-count" data-muted="true"/);
  assert.equal(spaceRowLabel(group({ muted: true })), "Climbing club, Notifications muted, 3 unread messages");
  assert.doesNotMatch(renderToStaticMarkup(<SpaceRowLines choice={group({})} />), /group.row.muted|data-muted/);
});

test("[Mentioned] comes before the draft and replaces the last message", () => {
  const html = renderToStaticMarkup(<SpaceRowLines choice={group({ mentioned: true, draft: "hello" })} />);
  assert.match(html, /data-testid="group.row.mentioned">\[Mentioned\] <\/span>See you at six/);
  assert.doesNotMatch(html, /group.row.draft/);
  assert.match(spaceRowLabel(group({ mentioned: true })), /, \[Mentioned\], /);
});

test("[Draft] shows the draft's first line, except on the row whose chat is on screen", () => {
  const html = renderToStaticMarkup(<SpaceRowLines choice={group({ draft: "> quote\n\nlunch at one?\nmore" })} />);
  assert.match(html, /data-testid="group.row.draft">\[Draft\] <\/span>lunch at one\?/);
  assert.doesNotMatch(html, /See you at six/);
  assert.match(spaceRowLabel(group({ draft: "lunch" })), /\[Draft\] lunch/);
  const shown = renderToStaticMarkup(<SpaceRowLines choice={group({ draft: "lunch", open: true })} hideDraft />);
  assert.doesNotMatch(shown, /group.row.draft/);
  assert.match(shown, /See you at six/);
});

test("a Group row draws no mark after its name; only a Boosted Group's label says Boosted", () => {
  for (const boosted of [true, false, undefined])
    assert.doesNotMatch(renderToStaticMarkup(<SpaceRowLines choice={group({ boosted })} />), /boost-badge|<svg/);
  assert.equal(spaceRowLabel(group({ boosted: true })), "Climbing club, Boosted, 3 unread messages");
  assert.equal(spaceRowLabel(group({ boosted: false, muted: true })), "Climbing club, Notifications muted, 3 unread messages");
  assert.equal(spaceRowLabel(group({ owner: undefined, boosted: true })), "Climbing club, 3 unread messages");
});

test("a Boosted picture has the accent ring and the corner zap; a Not boosted one is plain", () => {
  const boosted = renderToStaticMarkup(<BoostedPicture boosted size={48} shape="rounded"><i /></BoostedPicture>);
  assert.match(boosted, /class="boost-picture" data-boosted="true" data-shape="rounded"/);
  assert.match(boosted, /class="boost-picture-badge" aria-hidden="true"/);
  const plain = renderToStaticMarkup(<BoostedPicture boosted={false} size={48} shape="rounded"><i /></BoostedPicture>);
  assert.doesNotMatch(plain, /data-boosted|boost-picture-badge/);
  assert.match(renderToStaticMarkup(<BoostedPicture boosted size={28} shape="capsule" pop><i /></BoostedPicture>), /data-pop="true"/);
});

test("without a picture only a Boosted Group's name is followed by the filled zap", () => {
  assert.match(renderToStaticMarkup(<BoostBadge boosted />), /role="img" aria-label="Boosted"/);
  assert.equal(renderToStaticMarkup(<BoostBadge boosted={false} />), "");
  assert.match(renderToStaticMarkup(<BoostBadge boosted={false} labeled />), /Not boosted/);
});
