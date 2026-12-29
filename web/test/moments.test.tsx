import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderToStaticMarkup } from "react-dom/server";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { JSDOM } from "jsdom";
import type { ReactNode } from "react";
import { featureNames } from "../src/feature-names.ts";
import { t } from "../src/i18n/runtime.ts";
import {
  MOMENTS_CARD_VERSION,
  briefListPath,
  cardMedia,
  mediaDownloadName,
  mediaRatio,
  momentGame,
  momentTimeLabel,
  namesOrigin,
  printMomentPost,
} from "../src/moments.ts";
import { MomentsCardFooter, MomentsPostHeader, originIcon } from "../src/MomentsPost.tsx";
import { MomentsGameCover, MomentsMedia, MomentsPictureContent } from "../src/MomentsMedia.tsx";
import { MomentScoreSend, momentGroups, momentShareBody } from "../src/MomentGame.tsx";
import { SessionContext, type Session } from "../src/session.tsx";
import { spaceMark, spaceMarkLabel } from "../src/read-state-logic.ts";
import type { FeedCard } from "../src/api/types.ts";

const source = (path: string) =>
  readFileSync(new URL(`../src/${path}`, import.meta.url), "utf8");
const spaced = (value: string) => value.replace(/\s/gu, " ");
const fileId = `${"1".repeat(8)}-1111-4111-8111-${"1".repeat(12)}_med_${"ab".repeat(16)}`;

function render(node: ReactNode) {
  const cache = new QueryClient();
  const session = { api: {}, account: "alice" } as unknown as Session;
  try {
    return renderToStaticMarkup(
      <SessionContext.Provider value={session}>
        <QueryClientProvider client={cache}>{node}</QueryClientProvider>
      </SessionContext.Provider>,
    );
  } finally {
    cache.clear();
  }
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

test("capturing a Moments post or a full day prints only those posts and restores the feed", () => {
  const { window } = new JSDOM(`<main>
    <time datetime="2026-12-08">Yesterday</time>
    <section data-moment-post-id="morning">Morning</section>
    <section data-moment-post-id="afternoon">Afternoon</section>
    <section data-moment-post-id="older">Older</section>
    <button>Earlier posts</button>
  </main>`);
  const feed = window.document.querySelector("main")!;
  let prints = 0;
  try {
    window.print = () => {
      prints++;
      const included = [...feed.children].filter((child) => !child.hasAttribute("data-print-excluded"));
      assert.deepEqual(included.map((child) => child.textContent), ["Afternoon"]);
      assert.ok(included[0].hasAttribute("data-print-selected-post"));
    };
    printMomentPost(feed, "missing");
    printMomentPost(feed, "afternoon");
    assert.equal(prints, 1);
    window.dispatchEvent(new window.Event("afterprint"));
    assert.equal(feed.querySelector("[data-print-excluded], [data-print-selected-post]"), null);
    window.print = () => {
      prints++;
      const included = [...feed.children].filter((child) => !child.hasAttribute("data-print-excluded"));
      assert.deepEqual(included.map((child) => child.textContent), ["Morning", "Afternoon"]);
      assert.ok(included.every((child) => child.hasAttribute("data-print-selected-post")));
    };
    printMomentPost(feed, ["morning", "afternoon"]);
    assert.equal(prints, 2);
    window.dispatchEvent(new window.Event("afterprint"));
    assert.equal(feed.querySelector("[data-print-excluded], [data-print-selected-post]"), null);
  } finally {
    window.close();
  }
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
  const app = source("App.tsx");
  assert.match(app, /"\/feed": \{ to: "\/feed", get label\(\) \{ return featureNames\.moments/);
  const settings = source("Settings.tsx");
  assert.match(settings, /get today\(\) \{ return featureNames\.moments/);
  assert.match(settings, /t\("settings\.suggestionsMoments", \{ moments: featureNames\.moments \}\)/);
  assert.equal(t("settings.suggestionsMoments", { moments: featureNames.moments }), "Suggestions in Moments");
  assert.match(settings, /\["brief",\s*featureNames\.moments\]/);
  assert.match(settings, /t\("settings\.thesePreferencesSyncAcrossYour"\)/);
  assert.match(t("settings.thesePreferencesSyncAcrossYour"), /Turning off Moments alerts does not stop suggestions in Moments\./);
  const feed = source("Feed.tsx");
  assert.match(feed, /title=\{featureNames\.moments\}/);
  assert.match(feed, /t\("feed\.momentsPreferences", \{ moments: featureNames\.moments \}\)/);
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
  assert.match(source("SharePage.tsx"), /get post\(\) \{ return t\("featureNames\.moments"\)/);
  assert.match(source("SharedLinks.tsx"), /get post\(\) \{ return t\("featureNames\.moments"\)/);
});

test("Moments reads ask for card version 6, the first that opens games", () => {
  assert.equal(MOMENTS_CARD_VERSION, 6);
  assert.equal(
    briefListPath({ limit: 10 }),
    "/today/briefs?limit=10&cardVersion=6",
  );
  assert.equal(
    briefListPath({ limit: 10, cursor: "a+b/c=" }),
    "/today/briefs?limit=10&cardVersion=6&cursor=a%2Bb%2Fc%3D",
  );
  const feed = source("Feed.tsx");
  assert.match(feed, /briefListPath\(/);
  assert.doesNotMatch(feed, /cardVersion=4/);
});

test("a card's pictures are images only, each once, at most nine, and never without alt text", () => {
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
  const many = Array.from({ length: 10 }, (_, index) => ({
    ...image,
    fileId: `${fileId}${index}`,
  }));
  assert.deepEqual(
    cardMedia(card({ media: many })).map((item) => item.fileId),
    many.slice(0, 9).map((item) => item.fileId),
  );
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
      isNew
    />,
  );
  assert.match(impo, /src="\/app\/assets\/avatar-impo\.png"/);
  assert.match(impo, /personal-agent-avatar/);
  assert.doesNotMatch(impo, /moments-avatar/);
  assert.match(impo, /class="moments-author">Impo</);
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

test("a post's footer is a quiet row of icon buttons for Discuss, Star, the card's action and completion, and every card but Rewind and event posts can be hidden", () => {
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
  assert.match(html, />Discuss</);
  assert.match(
    html,
    /aria-label="Starred"[^>]*aria-pressed="true"|aria-pressed="true"[^>]*aria-label="Starred"/,
  );
  assert.match(html, /aria-pressed="false"[^>]*>(?:(?!<\/button>).)*>Mark done</);
  assert.match(html, /Reply with Impo/);
  assert.doesNotMatch(html, /data-variant="primary"/);
  assert.match(html, /Suggestion options/);
  const event = render(
    <MomentsCardFooter
      card={card({})}
      feedback={false}
      discuss={noop}
      star={noop}
      action={noop}
      complete={() => {}}
      hide={() => {}}
    />,
  );
  assert.doesNotMatch(event, /Suggestion options/);
  const rewind = render(
    <MomentsCardFooter
      card={card({ action: { id: "open", kind: "open_rewind", target: "r", label: "Open Rewind" } })}
      discuss={noop}
      star={noop}
      action={noop}
      complete={() => {}}
      hide={() => {}}
    />,
  );
  assert.doesNotMatch(rewind, /Suggestion options/);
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

test("two and nine pictures use square tiles in reading order", () => {
  const media = Array.from({ length: 9 }, (_, index) => ({
    fileId: `photo-${index}`,
    mediaType: "image/png",
    alt: `Picture ${index}`,
    width: 1200,
    height: 800,
  }));
  for (const [count, columns] of [[2, 2], [9, 3]]) {
    const gallery = render(<MomentsMedia media={media.slice(0, count)} title="" />);
    assert.match(gallery, new RegExp(`data-columns="${columns}"`));
    assert.equal((gallery.match(/aspect-ratio:1"/g) ?? []).length, count);
    assert.deepEqual(
      [...gallery.matchAll(/aria-label="Open picture: (Picture \d+)"/g)].map((match) => match[1]),
      media.slice(0, count).map((item) => item.alt),
    );
  }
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

test("a game card opens one system game with Play, under a small cover, and a game post has the dice origin", () => {
  const play = { id: "game:orbit", kind: "open_game", target: "orbit", label: "Play" };
  assert.equal(momentGame({ action: play }), "orbit");
  assert.equal(momentGame({ action: { ...play, target: "u-0123456789abcdef0123" } }), undefined);
  assert.equal(momentGame({ action: { ...play, target: "Orbit/1" } }), undefined);
  assert.equal(momentGame({ action: { ...play, kind: "open_rewind" } }), undefined);
  assert.equal(momentGame({}), undefined);
  const footer = render(
    <MomentsCardFooter card={card({ action: play })} feedback={false} discuss={async () => {}} star={async () => {}}
      action={async () => {}} complete={() => {}} hide={() => {}} />,
  );
  assert.match(footer, />Play</);
  assert.doesNotMatch(footer, /Suggestion options/);
  const cover = render(<MomentsGameCover media={{ fileId: "game_orbit_3", mediaType: "image/png", alt: "", width: 160, height: 160 }} />);
  assert.match(cover, /class="moments-game-cover"/);
  assert.match(cover, /aria-hidden="true"/);
  assert.doesNotMatch(cover, /moments-picture/);
  assert.notEqual(originIcon("game"), originIcon("impo"));
  assert.equal(originIcon("later"), originIcon("impo"));
  const feed = source("Feed.tsx");
  assert.match(feed, /a\.kind === "open_game" && !api\.owner && card\.id && momentGame\(\{ action: a \}\)/);
  assert.match(feed, /momentGame\(card\) \? \(/);
  const dialog = source("MomentGame.tsx");
  assert.match(dialog, /"\/mini-games\/moment-pack", \{ version: 1, moment: \{ post: launch\.post, card: launch\.card \} \}/);
  assert.match(dialog, /readGamePackage\(response, \{ game: launch\.game, kind: "score" \}/);
  assert.match(dialog, /chatDeliveryClient\(account, group\.owner\)\.mutate\("\/mini-games\/share"/);
});

test("a score goes to one of the person's groups, named by the card, with one message ID per group", () => {
  assert.deepEqual(momentGroups([
    { owner: undefined, title: "My Impo" },
    { owner: "g1", title: "Family" },
    { owner: "g2", title: "Invite only", inviteRequired: true },
    { owner: "g3", title: "Team" },
  ]), [{ owner: "g1", name: "Family" }, { owner: "g3", name: "Team" }]);
  assert.deepEqual(momentShareBody({ post: "p", card: "c", game: "orbit" }, 12, "m"),
    { version: 1, clientMessageId: "m", game: "orbit", score: 12, moment: { post: "p", card: "c" } });
  const send = () => {};
  assert.equal(render(<MomentScoreSend groups={[]} sent={[]} send={send} />), "");
  const one = render(<MomentScoreSend groups={[{ owner: "g1", name: "Family" }]} sent={[]} send={send} />);
  assert.match(one, /Send score to Family/);
  const done = render(<MomentScoreSend groups={[{ owner: "g1", name: "Family" }]} sent={["g1"]} send={send} />);
  assert.match(done, /disabled/);
  const many = render(<MomentScoreSend groups={[{ owner: "g1", name: "Family" }, { owner: "g3", name: "Team" }]} sent={[]} send={send} />);
  assert.match(many, /Send score to a group/);
});
