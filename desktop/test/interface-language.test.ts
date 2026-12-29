import assert from 'node:assert/strict';
import test from 'node:test';
import { DesktopApi } from '../src/api';
import { applyDesktopLanguage, t } from '../src/language';

test('the native catalog and desktop API use the same system language and preference', async () => {
  const seen: (string | null)[] = [];
  const api = new DesktopApi('https://impo.ai', () => 'token', async (_url, init) => {
    seen.push(new Headers(init?.headers).get('Accept-Language'));
    return new Response('{}');
  });
  try {
    await applyDesktopLanguage('system', ['zh-HK', 'en']);
    assert.equal(t('app.name'), '應諾');
    await api.request('/profile');
    await applyDesktopLanguage('zh-CN', ['zh-HK', 'en']);
    assert.equal(t('app.name'), '应诺');
    await api.request('/profile');
    assert.deepEqual(seen, ['zh-TW', 'zh-CN']);
  } finally {
    await applyDesktopLanguage('system', ['en']);
  }
});
