import test from "node:test";
import assert from "node:assert/strict";
import {
  attachmentVideo, expectedVideoBytes, freshStreamLink, isVideoType, maxUploadBytes, parseStreamLink, parseVideo, videoBitrate,
  videoDurationLabel, videoFileName, videoFrameRate, videoMegabytes, videoRules, videoTarget,
} from "../src/video-rules";

test("the send copy keeps the shape, fits 1280 px on its long side, is never enlarged and has even sides", () => {
  assert.deepEqual(videoTarget(3840, 2160), { width: 1280, height: 720 });
  assert.deepEqual(videoTarget(2160, 3840), { width: 720, height: 1280 });
  assert.deepEqual(videoTarget(1920, 1080), { width: 1280, height: 720 });
  assert.deepEqual(videoTarget(1280, 720), { width: 1280, height: 720 });
  assert.deepEqual(videoTarget(640, 480), { width: 640, height: 480 });
  assert.deepEqual(videoTarget(641, 361), { width: 640, height: 360 });
  assert.deepEqual(videoTarget(1440, 1080), { width: 1280, height: 960 });
  assert.deepEqual(videoTarget(5000, 3), { width: 1280, height: 2 });
  assert.deepEqual(videoTarget(0, 0), { width: 2, height: 2 });
});

test("video bitrate is 2 Mbps or the lower source rate, never under 250 kbps; frame rate is at most 30", () => {
  assert.equal(videoBitrate(undefined), 2_000_000);
  assert.equal(videoBitrate(0), 2_000_000);
  assert.equal(videoBitrate(Number.NaN), 2_000_000);
  assert.equal(videoBitrate(12_000_000), 2_000_000);
  assert.equal(videoBitrate(1_200_000), 1_200_000);
  assert.equal(videoBitrate(90_000), 250_000);
  assert.equal(videoFrameRate(undefined), 30);
  assert.equal(videoFrameRate(59.94), 30);
  assert.equal(videoFrameRate(29.97), 30);
  assert.equal(videoFrameRate(24), 24);
  assert.equal(videoFrameRate(0.2), 1);
  assert.deepEqual([videoRules.audioBitrate, videoRules.audioChannels, videoRules.audioSampleRate], [128_000, 2, 44_100]);
});

test("a video of any length can be sent up to 200 MiB; other files stay at 10 MiB", () => {
  assert.equal(videoMegabytes(209_715_200), 200);
  assert.equal(videoMegabytes(209_715_201), 200.1);
  assert.equal(expectedVideoBytes(210_000_000, 0.5), 420_000_000);
  assert.equal(expectedVideoBytes(210_000_000, 0), 210_000_000);
  assert.equal(maxUploadBytes("video/mp4"), 209_715_200);
  assert.equal(maxUploadBytes("VIDEO/QuickTime; codecs=hvc1"), 209_715_200);
  assert.equal(maxUploadBytes("image/jpeg"), 10 * 1024 * 1024);
  assert.equal(maxUploadBytes(""), 10 * 1024 * 1024);
  assert.equal(isVideoType("video/mp4"), true);
  assert.equal(isVideoType("application/mp4"), false);
  assert.equal(isVideoType(undefined), false);
});

test("durations read m:ss, or h:mm:ss from an hour, rounded to the second and at least 0:01", () => {
  assert.equal(videoDurationLabel(0), "0:00");
  assert.equal(videoDurationLabel(1), "0:01");
  assert.equal(videoDurationLabel(1_499), "0:01");
  assert.equal(videoDurationLabel(1_500), "0:02");
  assert.equal(videoDurationLabel(59_600), "1:00");
  assert.equal(videoDurationLabel(300_000), "5:00");
  assert.equal(videoDurationLabel(3_599_400), "59:59");
  assert.equal(videoDurationLabel(3_600_000), "1:00:00");
  assert.equal(videoDurationLabel(3_725_000), "1:02:05");
});

test("the send copy is named Video-<8 hex>.mp4", () => {
  assert.equal(videoFileName("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"), "Video-0f1e2d3c.mp4");
  assert.match(videoFileName(), /^Video-[\da-f]{8}\.mp4$/);
});

test("a part's video description is read only inside the contract's ranges", () => {
  assert.deepEqual(parseVideo({ durationMs: 12_345, width: 1280, height: 720 }), { durationMs: 12_345, width: 1280, height: 720 });
  for (const value of [
    undefined, null, [], "video", {},
    { durationMs: 0, width: 1280, height: 720 },
    { durationMs: 86_400_001, width: 1280, height: 720 },
    { durationMs: 1000, width: 16_385, height: 720 },
    { durationMs: 1000, width: 1280.5, height: 720 },
    { durationMs: "1000", width: 1280, height: 720 },
    { durationMs: 1000, width: 1280 },
  ]) assert.equal(parseVideo(value), undefined, JSON.stringify(value));
  assert.equal(attachmentVideo(1, 1, 1)?.durationMs, 1);
  assert.equal(attachmentVideo(1, 0, 1), undefined);
});

test("a stream link must be HTTPS without credentials and is renewed a minute before it expires", () => {
  const now = Date.parse("2026-12-12T10:00:00Z");
  const link = parseStreamLink({ url: "https://files.example.com/v.mp4?X-Amz-Signature=abc", expiresAt: "2026-12-12T11:00:00Z" });
  assert.ok(link);
  assert.equal(freshStreamLink(link, now), true);
  assert.equal(freshStreamLink(link, Date.parse("2026-12-12T10:58:59Z")), true);
  assert.equal(freshStreamLink(link, Date.parse("2026-12-12T10:59:00Z")), false);
  for (const value of [
    undefined, {}, { url: "http://files.example.com/v.mp4", expiresAt: "2026-12-12T11:00:00Z" },
    { url: "https://user:secret@files.example.com/v.mp4", expiresAt: "2026-12-12T11:00:00Z" },
    { url: "https://files.example.com/v.mp4", expiresAt: "soon" },
    { url: "not a link", expiresAt: "2026-12-12T11:00:00Z" },
  ]) assert.equal(parseStreamLink(value), undefined, JSON.stringify(value));
});
