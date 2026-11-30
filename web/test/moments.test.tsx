import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderToStaticMarkup } from "react-dom/server";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { featureNames } from "../src/feature-names.ts";
import {
  MOMENTS_CARD_VERSION,
  briefListPath,
  cardMedia,
  mediaDownloadName,
  mediaRatio,
  momentTimeLabel,
  namesOrigin,
} from "../src/moments.ts";
import { MomentsCardFooter, MomentsPostHeader } from "../src/MomentsPost.tsx";
import { MomentsMedia, MomentsPictureContent } from "../src/MomentsMedia.tsx";
import { SessionContext, type Session } from "../src/session.tsx";
import { spaceMark, spaceMarkLabel } from "../src/read-state-logic.ts";
import { modelFooter } from "../src/models.ts";
import type { FeedCard } from "../src/api/types.ts";

const source = (path: string) =>
  readFileSync(new URL(`../src/${path}`, import.meta.url), "utf8");
const spaced = (value: string) => value.replace(/\s/gu, " ");
const fileId = `${"1".repeat(8)}-1111-4111-8111-${"1".repeat(12)}_med_${"ab".repeat(16)}`;

function render(node: ReactNode) {
  const cache = new QueryClient();
  const session = { api: {}, account: "alice" } as unknown as Session;
  return renderToStaticMarkup(
    <SessionContext.Provider value={session}>
      <QueryClientProvider client={cache}>{node}</QueryClientProvider>
    </SessionContext.Provider>,
  );
}

const card = (patch: Partial<FeedCard> = {}): FeedCard => ({
  id: "c".repeat(24),
  style: "reflection",
  eyebrow: "Ukiyo-e woodblock",
  title: "A walk between two meetings",
  body: "How the picture was made.",
  bullets: [],
  sourceIds: [],
  links: [],
  ...patch,
});

test("the background feed is named Moments everywhere people read it, as the feature-name table says", () => {
  assert.equal(featureNames.moments, "Moments");
  const table = readFileSync(
    new URL("../../contracts/feature-names.md", import.meta.url),
    "utf8",
  );
  assert.match(table, /^\| Background posts \| Moments \|/m);
  assert.equal(
    spaceMarkLabel(spaceMark({ ownerId: "o", chatUnread: 0, todayNew: true })),
    "New posts in Moments",
  );
  assert.match(modelFooter(), /next reply and Moments post/);
  const app = source("App.tsx");
  assert.match(app, /"\/feed": \{ to: "\/feed", label: featureNames\.moments/);
  const settings = source("Settings.tsx");
  assert.match(settings, /today: featureNames\.moments/);
  assert.match(settings, /Suggestions in \$\{featureNames\.moments\}/);
  assert.match(settings, /brief: featureNames\.moments/);
  assert.match(
    settings,
    /Turning off Moments alerts does not stop suggestions in Moments\./,
  );
  const feed = source("Feed.tsx");
  assert.match(feed, /title=\{featureNames\.moments\}/);
  assert.match(feed, /\$\{featureNames\.moments\} preferences/);
  for (const file of [
    "App.tsx",
    "Settings.tsx",
    "Feed.tsx",
    "SharePage.tsx",
    "SharedLinks.tsx",
  ]) {
    const text = source(file);
    for (const old of [
      'label: "Today"',
      '"Suggestions in Today"',
      'brief: "Today"',
      'post: "Today"',
      "Today preferences",
      "from Today.",
    ])
      assert.ok(!text.includes(old), `${file} still says ${old}`);
  }
  assert.match(source("SharePage.tsx"), /post: "Moments"/);
  assert.match(source("SharedLinks.tsx"), /post: "Moments"/);
});

test("Moments reads ask for card version 5, the first that carries pictures", () => {
  assert.equal(MOMENTS_CARD_VERSION, 5);
  assert.equal(
    briefListPath({ limit: 10 }),
    "/today/briefs?limit=10&cardVersion=5",
  );
  assert.equal(
    briefListPath({ limit: 10, cursor: "a+b/c=" }),
    "/today/briefs?limit=10&cardVersion=5&cursor=a%2Bb%2Fc%3D",
  );
  const feed = source("Feed.tsx");
  assert.match(feed, /briefListPath\(/);
  assert.doesNotMatch(feed, /cardVersion=4/);
});

test("a card's pictures are images only, each once, at most four, and never without alt text", () => {
  const image = {
    fileId,
    mediaType: "image/png",
    alt: "A red sun over blue hills",
  };
  assert.deepEqual(cardMedia(card()), []);
  assert.deepEqual(cardMedia(card({ media: [image] })), [image]);
  assert.deepEqual(
    cardMedia(card({ media: [{ ...image, width: 800, height: 1000 }] })),
    [{ ...image, width: 800, height: 1000 }],
  );
  assert.deepEqual(
    cardMedia(card({ media: [{ ...image, width: 0, height: 1000 }] })),
    [image],
  );
  assert.deepEqual(cardMedia(card({ media: [{ ...image, alt: "  " }] })), [
    { ...image, alt: "A walk between two meetings" },
  ]);
  assert.deepEqual(
    cardMedia(card({ title: "", media: [{ ...image, alt: "" }] })),
    [{ ...image, alt: "Picture" }],
  );
  assert.deepEqual(cardMedia(card({ media: [image, image] })), [image]);
  assert.deepEqual(
    cardMedia(card({ media: [{ ...image, mediaType: "video/mp4" }] })),
    [],
  );
  assert.deepEqual(
    cardMedia(card({ media: [{ ...image, fileId: "a/b" }] })),
    [],
  );
  const many = Array.from({ length: 6 }, (_, index) => ({
    ...image,
    fileId: `${fileId}${index}`,
  }));
  assert.equal(cardMedia(card({ media: many })).length, 4);
  assert.deepEqual(
    cardMedia({ title: "x", media: "nope" as unknown as FeedCard["media"] }),
    [],
  );
});

test("a picture keeps its own shape and saves under the delivered-image name", () => {
  assert.equal(mediaRatio({ width: 800, height: 1000 }), 0.8);
  assert.equal(mediaRatio({}), undefined);
  assert.equal(mediaRatio({ width: 800 }), undefined);
  assert.equal(
    mediaDownloadName({ fileId, mediaType: "image/png" }),
    "image-abababab.png",
  );
  assert.equal(
    mediaDownloadName({ fileId, mediaType: "image/jpeg" }),
    "image-abababab.jpg",
  );
  assert.equal(
    mediaDownloadName({ fileId, mediaType: "image/svg+xml" }),
    "image-abababab.svg",
  );
});

test("a post's time is the time today, Yesterday, or the date", () => {
  const now = new Date(2026, 10, 28, 22, 5);
  const at = (...parts: [number, number, number, number, number]) =>
    new Date(...parts).toISOString();
  assert.equal(
    spaced(momentTimeLabel(at(2026, 10, 28, 21, 41), now, "en-US")),
    "9:41 PM",
  );
  assert.equal(
    momentTimeLabel(at(2026, 10, 27, 23, 59), now, "en-US"),
    "Yesterday",
  );
  assert.equal(
    momentTimeLabel(at(2026, 10, 27, 0, 1), now, "en-US"),
    "Yesterday",
  );
  assert.equal(momentTimeLabel(at(2026, 10, 24, 9, 0), now, "en-US"), "Nov 24");
  assert.equal(
    momentTimeLabel(at(2025, 11, 31, 9, 0), now, "en-US"),
    "Dec 31, 2025",
  );
  assert.equal(
    spaced(momentTimeLabel(at(2026, 10, 29, 7, 0), now, "en-US")),
    "7:00 AM",
  );
  assert.equal(momentTimeLabel("not a time", now, "en-US"), "");
});

test("a post's time, Yesterday and date are in the post's time zone, not the browser's", () => {
  const label = (value: string, now: string, timeZone?: string) =>
    spaced(momentTimeLabel(value, Date.parse(now), "en-US", timeZone));
  const browser = new Intl.DateTimeFormat().resolvedOptions().timeZone;
  const zones = ["UTC", "Asia/Shanghai", "America/Los_Angeles"];
  const cases: [string, string, string[]][] = [
    [
      "2026-11-28T12:36:00Z",
      "2026-11-28T14:05:00Z",
      ["12:36 PM", "8:36 PM", "4:36 AM"],
    ],
    [
      "2026-11-27T20:00:00Z",
      "2026-11-28T02:00:00Z",
      ["Yesterday", "4:00 AM", "12:00 PM"],
    ],
    [
      "2026-11-25T20:00:00Z",
      "2026-11-28T02:00:00Z",
      ["Nov 25", "Nov 26", "Nov 25"],
    ],
    [
      "2025-12-31T20:00:00Z",
      "2026-11-28T02:00:00Z",
      ["Dec 31, 2025", "Jan 1", "Dec 31, 2025"],
    ],
  ];
  for (const [value, now, expected] of cases) {
    assert.deepEqual(
      zones.map((zone) => label(value, now, zone)),
      expected,
    );
    const local = label(value, now);
    assert.equal(label(value, now, browser), local);
    assert.equal(label(value, now, "Mars/Base"), local);
    assert.equal(label(value, now, ""), local);
  }
  const createdAt = "2026-11-28T12:36:00Z";
  const timeZone = "Pacific/Kiritimati";
  const html = render(
    <MomentsPostHeader
      brief={{ origin: "impo", label: "Impo", createdAt, timeZone }}
    />,
  );
  const expected = momentTimeLabel(createdAt, Date.now(), undefined, timeZone);
  assert.ok(html.includes(`>${expected}</time>`));
  assert.match(html, /title="[^"]*(GMT|UTC)\+14"/);
});

test("a post's header is the agent's chosen look, its name and the time; only another producer is named, after the time", () => {
  const createdAt = new Date().toISOString();
  const impo = render(
    <MomentsPostHeader
      brief={{
        origin: "impo",
        label: "Impo",
        createdAt,
        completedAt: createdAt,
      }}
      look={{ assistantName: "impo", avatarIndex: 1 }}
      isNew
    />,
  );
  assert.match(impo, /src="\/app\/assets\/avatar-mist\.png"/);
  assert.match(impo, /personal-agent-avatar/);
  assert.doesNotMatch(impo, /moments-avatar/);
  assert.match(impo, /class="moments-author">impo</);
  assert.match(impo, /data-testid="brief-new"/);
  assert.match(impo, new RegExp(`datetime="${createdAt}"`, "i"));
  assert.doesNotMatch(impo, /moments-origin"/);
  const rewind = render(
    <MomentsPostHeader
      brief={{ origin: "rewind", label: "Rewind", createdAt }}
    />,
  );
  assert.match(rewind, /class="moments-origin">Rewind</);
  assert.match(
    rewind,
    /<\/time><span aria-hidden="true"> · <\/span><svg[^>]*moments-origin-icon[\s\S]*class="moments-origin">Rewind</,
  );
  assert.doesNotMatch(rewind, /brief-new/);
  assert.match(rewind, /src="\/app\/assets\/avatar-impo\.png"/);
  const devicePhoto = render(
    <MomentsPostHeader
      brief={{ origin: "impo", label: "Impo", createdAt }}
      look={{ avatarIndex: 6 }}
    />,
  );
  assert.match(devicePhoto, /class="brand-mark moments-avatar"/);
  assert.match(devicePhoto, /class="impo-mark/);
  assert.doesNotMatch(devicePhoto, /personal-agent-avatar/);
  assert.equal(namesOrigin(undefined), false);
  assert.equal(namesOrigin("impo"), false);
  assert.equal(namesOrigin("trigger"), true);
});

test("a post's title, body and bullets are selectable; its header, eyebrow and footer are not", () => {
  const css = source("styles.ts");
  assert.ok(
    css.includes(
      ".moments-card .moments-title,.moments-card>.markdown,.moments-card .feed-bullets{-webkit-user-select:text;user-select:text}",
    ),
  );
  assert.ok(
    css.includes(
      ".moments-post-header,.moments-eyebrow,.moments-actions{-webkit-user-select:none;user-select:none}",
    ),
  );
  const blocked = [...css.matchAll(/([^{}]+)\{[^}]*user-select:none/g)]
    .map((rule) => rule[1]!)
    .filter((selector) =>
      /moments|feed-card|feed-bullets|markdown|brief/.test(selector),
    );
  assert.deepEqual(blocked, [
    ".moments-post-header,.moments-eyebrow,.moments-actions",
  ]);
  const feed = source("Feed.tsx");
  const article = feed.slice(
    feed.indexOf('as="article"'),
    feed.indexOf("<MomentsMedia"),
  );
  assert.doesNotMatch(article, /onClick|onPointer|onMouse|onTouch/);
});

test("a post's footer is a quiet row of icon buttons for Discuss, Star, the card's action and completion", () => {
  const noop = async () => {};
  const html = render(
    <MomentsCardFooter
      card={card({
        intent: "reply",
        completed: false,
        starred: true,
        action: {
          id: "reply",
          kind: "open_task",
          target: "t",
          label: "Reply with Impo",
        },
      })}
      discuss={noop}
      star={noop}
      action={noop}
      complete={() => {}}
      hide={() => {}}
    />,
  );
  assert.match(html, /aria-label="Discuss"/);
  assert.match(
    html,
    /aria-label="Starred"[^>]*aria-pressed="true"|aria-pressed="true"[^>]*aria-label="Starred"/,
  );
  assert.match(
    html,
    /aria-label="Done"[^>]*aria-pressed="false"|aria-pressed="false"[^>]*aria-label="Done"/,
  );
  assert.match(html, /Reply with Impo/);
  assert.doesNotMatch(html, /data-variant="primary"/);
  assert.doesNotMatch(html, /Suggestion options/);
  const suggestion = render(
    <MomentsCardFooter
      card={card({ type: "suggestion" })}
      discuss={noop}
      star={noop}
      action={noop}
      complete={() => {}}
      hide={() => {}}
    />,
  );
  assert.match(suggestion, /Suggestion options/);
  assert.doesNotMatch(suggestion, /aria-label="Done"/);
});

test("a picture opens full screen from a button named by its alt text and keeps its own aspect ratio", () => {
  const alt = "A red sun over blue hills";
  const sized = render(
    <MomentsMedia
      media={[
        { fileId, mediaType: "image/png", alt, width: 1200, height: 800 },
      ]}
      title="A walk"
    />,
  );
  assert.match(sized, new RegExp(`aria-label="Open picture: ${alt}"`));
  assert.match(sized, /data-testid="moments-picture"/);
  assert.match(sized, /aspect-ratio:1\.5/);
  assert.match(
    sized,
    new RegExp(
      `<[^>]*role="img"[^>]*aria-label="${alt}"|<[^>]*aria-label="${alt}"[^>]*role="img"`,
    ),
  );
  const unsized = render(
    <MomentsMedia
      media={[{ fileId, mediaType: "image/png", alt }]}
      title="A walk"
    />,
  );
  assert.match(unsized, /aspect-ratio:0\.8/);
  assert.equal(render(<MomentsMedia media={[]} title="A walk" />), "");
});

test("a loaded picture is the image itself with the card's alt text; a failed one offers the viewer", () => {
  const alt = "A red sun over blue hills";
  const loaded = renderToStaticMarkup(
    <MomentsPictureContent url="blob:moments" alt={alt} />,
  );
  assert.match(loaded, /<img/);
  assert.match(loaded, /src="blob:moments"/);
  assert.match(loaded, new RegExp(`alt="${alt}"`));
  const failed = renderToStaticMarkup(
    <MomentsPictureContent failed alt={alt} />,
  );
  assert.doesNotMatch(failed, /<img/);
  assert.match(failed, /View image/);
  const loading = renderToStaticMarkup(
    <MomentsPictureContent loading alt={alt} />,
  );
  assert.match(loading, /Loading…/);
});
