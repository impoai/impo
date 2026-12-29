import assert from 'node:assert/strict';
import test from 'node:test';
import { ATTENTION_IDLE_SECONDS, SessionNotifications, desktopAttention, desktopNotice, noticeSession, sameAttention } from '../src/notice';

const notice = { eventId: 'e1', sessionId: 's1', ownerId: 'o1', category: 'tasks', targetId: 't1', title: 'Research', body: 'The result.', failed: false };

test('a notice from the page is shown only when it is complete', () => {
  assert.deepEqual(desktopNotice({ ...notice, extra: 'dropped' }), notice);
  for (const broken of [null, 'notice', { ...notice, category: 'brief' }, { ...notice, title: ' ' }, { ...notice, sessionId: '../x' }, { ...notice, failed: 'no' }, { ...notice, body: 3 }])
    assert.throws(() => desktopNotice(broken), /Invalid notice/);
  assert.equal(noticeSession('s1'), 's1');
  for (const broken of [undefined, '', 's 1', 3]) assert.throws(() => noticeSession(broken), /Invalid session/);
});

test('Desktop is active with a visible window and input in the last 60 seconds', () => {
  const shown = { visible: true, minimized: false, locked: false, idleSeconds: 0 };
  assert.equal(ATTENTION_IDLE_SECONDS, 60);
  assert.deepEqual(desktopAttention(shown), { visible: true, active: true });
  assert.deepEqual(desktopAttention({ ...shown, idleSeconds: 59 }), { visible: true, active: true });
  assert.deepEqual(desktopAttention({ ...shown, idleSeconds: 60 }), { visible: true, active: false });
  assert.deepEqual(desktopAttention({ ...shown, locked: true }), { visible: true, active: false });
  assert.deepEqual(desktopAttention({ ...shown, minimized: true }), { visible: false, active: false });
  assert.deepEqual(desktopAttention({ ...shown, visible: false }), { visible: false, active: false });
  assert.equal(sameAttention({ visible: true, active: true }, { visible: true, active: true }), true);
  assert.equal(sameAttention({ visible: true, active: true }, { visible: true, active: false }), false);
});

test('one native notification per session: a newer one replaces it, and a read clears it', () => {
  const made = (name: string) => ({ name, closed: false, close() { this.closed = true; } });
  const shown = new SessionNotifications<ReturnType<typeof made>>();
  const first = shown.show('S1', made('first'));
  const second = shown.show('s1', made('second'));
  const other = shown.show('s2', made('other'));
  assert.equal(first.closed, true);
  assert.equal(second.closed, false);
  assert.equal(shown.size, 2);
  shown.forget('s1', first);
  assert.equal(shown.size, 2);
  shown.clear('S1');
  assert.equal(second.closed, true);
  assert.equal(other.closed, false);
  shown.clear('s1');
  shown.forget('s2', other);
  assert.equal(shown.size, 0);
  const chat = shown.show('s1', made('chat'), 'chat');
  const last = shown.show('s3', made('last'), 'tasks');
  shown.clearCategory('chat');
  assert.equal(chat.closed, true);
  assert.equal(last.closed, false);
  shown.clearAll();
  assert.equal(last.closed, true);
  assert.equal(shown.size, 0);
});
