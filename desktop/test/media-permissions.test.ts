import assert from 'node:assert/strict';
import test from 'node:test';
import { rendererPermissionAllowed, type RendererPermissionInput } from '../src/media-permissions';

const origin = 'https://impo.ai';
const audio: RendererPermissionInput = {
  permission: 'media', owned: true, mainFrameURL: `${origin}/app/`,
  requestingURL: `${origin}/app/`, isMainFrame: true,
  securityOrigin: origin, mediaTypes: ['audio'],
};
const allowed = (patch: Partial<RendererPermissionInput> = {}, applicationOrigin = origin) =>
  rendererPermissionAllowed({ ...audio, ...patch }, applicationOrigin);

test('owned application microphone requests and checks accept the Electron audio details', () => {
  assert.equal(allowed(), true);
  assert.equal(allowed({ requestingOrigin: `${origin}/`, embeddingOrigin: origin }), true);
  assert.equal(allowed({ mainFrameURL: `${origin}/app`, requestingURL: `${origin}/app?view=chat#composer` }), true);
  assert.equal(allowed({ mainFrameURL: `${origin}/app/conversations/task`, requestingURL: `${origin}/app/conversations/task` }), true);
});

test('the owned application camera is allowed on its own, for the composer photo', () => {
  assert.equal(allowed({ mediaTypes: ['video'] }), true);
  assert.equal(allowed({ mediaTypes: ['video'], owned: false }), false);
  assert.equal(allowed({ mediaTypes: ['video'], isMainFrame: false }), false);
  assert.equal(allowed({ mediaTypes: ['video'], mainFrameURL: 'https://foreign.example/app/' }), false);
});

test('combined audio/video, unknown media and absent media details stay denied', () => {
  for (const mediaTypes of [undefined, [], ['audio', 'video'], ['video', 'audio'], ['unknown'], ['audio', 'unknown']]) {
    assert.equal(allowed({ mediaTypes }), false, JSON.stringify(mediaTypes));
  }
  for (const permission of ['display-capture', 'speaker-selection', 'mediaKeySystem', 'geolocation', 'notifications', 'unknown']) {
    assert.equal(allowed({ permission }), false, permission);
  }
});

test('subframes and foreign web contents cannot borrow the application microphone grant', () => {
  assert.equal(allowed({ owned: false }), false);
  assert.equal(allowed({ isMainFrame: false }), false);
  assert.equal(allowed({ isMainFrame: undefined }), false);
  assert.equal(allowed({ requestingURL: undefined }), false);
  assert.equal(allowed({ requestingURL: `${origin}/app/embedded`, isMainFrame: false }), false);
  assert.equal(allowed({ requestingURL: 'https://foreign.example/app/', isMainFrame: false }), false);
});

test('navigation outside the bundled app and inconsistent frame origins revoke access', () => {
  for (const url of [`${origin}/`, `${origin}/application`, `${origin}/api/v1/chat`, `${origin}/app/../`, `${origin}/app/%2e%2e/`, 'https://foreign.example/app/', 'http://impo.ai/app/', 'https://impo.ai:8443/app/']) {
    assert.equal(allowed({ mainFrameURL: url }), false, `main document ${url}`);
    assert.equal(allowed({ requestingURL: url }), false, `requesting document ${url}`);
  }
  for (const field of ['requestingOrigin', 'securityOrigin', 'embeddingOrigin'] as const) {
    for (const value of ['https://foreign.example', 'http://impo.ai', 'https://impo.ai:8443', 'null', '']) {
      assert.equal(allowed({ [field]: value }), false, `${field}: ${value}`);
    }
  }
});

test('malformed and opaque URLs deny safely without throwing or accepting credentials', () => {
  for (const value of ['', 'not a URL', '/app/', 'https://[invalid/app', 'file:///app/', 'about:blank', 'data:text/html,app', 'blob:https://impo.ai/app/', 'https://someone@impo.ai/app/']) {
    assert.equal(allowed({ mainFrameURL: value }), false, `main URL ${value}`);
    assert.equal(allowed({ requestingURL: value }), false, `requesting URL ${value}`);
    assert.equal(allowed({ securityOrigin: value }), false, `security origin ${value}`);
  }
  assert.equal(allowed({}, 'invalid application origin'), false);
  assert.equal(allowed({}, 'file:///app/'), false);
});

test('clipboard writes remain available only to the same owned main document', () => {
  const clipboard = { ...audio, permission: 'clipboard-sanitized-write', mediaTypes: undefined };
  assert.equal(rendererPermissionAllowed(clipboard, origin), true);
  assert.equal(rendererPermissionAllowed({ ...clipboard, owned: false }, origin), false);
  assert.equal(rendererPermissionAllowed({ ...clipboard, isMainFrame: false }, origin), false);
  assert.equal(rendererPermissionAllowed({ ...clipboard, requestingURL: `${origin}/` }, origin), false);
  assert.equal(rendererPermissionAllowed({ ...clipboard, permission: 'clipboard-read' }, origin), false);
});

test('development audio access stays bound to the configured loopback origin and port', () => {
  const development = 'http://127.0.0.1:5186';
  const input = { ...audio, mainFrameURL: `${development}/app/`, requestingURL: `${development}/app/`, securityOrigin: development };
  assert.equal(rendererPermissionAllowed(input, development), true);
  assert.equal(rendererPermissionAllowed({ ...input, requestingURL: 'http://127.0.0.1:5187/app/' }, development), false);
  assert.equal(rendererPermissionAllowed({ ...input, securityOrigin: 'http://localhost:5186' }, development), false);
  assert.equal(rendererPermissionAllowed(input, origin), false);
});
