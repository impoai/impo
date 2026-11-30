import test from 'node:test';
import assert from 'node:assert/strict';
import { chartAxis } from '../src/chart-axis';

test('chart domains include zero and every value without degenerate or fractional-noise ticks', () => {
  for (const values of [[0], [], [2, 2], [-3, 12], [-9, -3], [1e12, -1e12], [0.001, 0.003], [Number.MIN_VALUE], [-Number.MIN_VALUE]]) {
    const axis = chartAxis(values);
    assert.ok(axis.low <= 0 && axis.high >= 0 && axis.low < axis.high);
    assert.ok(values.every(value => value >= axis.low && value <= axis.high));
    assert.ok(axis.ticks.includes(0));
    assert.ok(axis.ticks.length <= 8);
    assert.ok(axis.ticks.every(Number.isFinite));
  }
  assert.deepEqual(chartAxis([-3, 12]).ticks, [-5, 0, 5, 10, 15]);
});
