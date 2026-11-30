/** A zero-inclusive linear domain with readable ticks, including negative-only data. */
export function chartAxis(values: number[]) {
  const min = Math.min(0, ...values), max = Math.max(0, ...values);
  const rough = Math.max(Number.MIN_VALUE, (max - min || 1) / 4);
  const power = Math.max(Number.MIN_VALUE, 10 ** Math.floor(Math.log10(rough)));
  const step = ([1, 2, 5, 10].find(n => n * power >= rough) ?? 10) * power;
  const low = Math.floor(min / step) * step, high = Math.ceil(max / step) * step || (min === 0 ? step * 2 : 0);
  const ticks = Array.from({ length: Math.round((high - low) / step) + 1 }, (_, i) => Number((low + i * step).toPrecision(12)));
  return { low, high, ticks };
}
