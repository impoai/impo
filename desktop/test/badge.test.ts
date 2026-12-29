import assert from 'node:assert/strict';
import test from 'node:test';
import { dockBadgeCount, trayIconKind } from '../src/badge';

test('the Dock badge takes a whole, non-negative count; 0 clears it', () => {
  assert.equal(dockBadgeCount(0), 0);
  assert.equal(dockBadgeCount(3), 3);
  assert.equal(dockBadgeCount(120), 120);
  for (const value of [-1, 1.5, NaN, Infinity, '3', null, undefined, 1_000_000])
    assert.throws(() => dockBadgeCount(value), /Invalid badge count/);
});

test('the menu-bar icon shows the unread dot while the badge is above 0, and a ready update wins', () => {
  assert.equal(trayIconKind(false, 0), 'normal');
  assert.equal(trayIconKind(false, 1), 'unread');
  assert.equal(trayIconKind(false, 42), 'unread');
  assert.equal(trayIconKind(true, 0), 'update');
  assert.equal(trayIconKind(true, 5), 'update');
});
