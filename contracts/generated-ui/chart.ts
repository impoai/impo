export const chartTypes = ['line', 'bar', 'pie', 'donut'] as const;
export type ChartType = typeof chartTypes[number];
export interface ChartPoint { value: number; label?: string }
export interface ChartSeries { name?: string; data: ChartPoint[] }
export interface ChartData { xAxis?: string[]; series: ChartSeries[] }

const label = { type: 'string', maxLength: 120 };
export const chartDataSchema = {
  type: 'object', additionalProperties: false, required: ['series'],
  properties: {
    xAxis: { type: 'array', maxItems: 64, items: label },
    series: { type: 'array', maxItems: 8, items: {
      type: 'object', additionalProperties: false, required: ['data'], properties: {
        name: label,
        data: { type: 'array', maxItems: 64, items: {
          type: 'object', additionalProperties: false, required: ['value'], properties: {
            value: { type: 'number', minimum: -1e12, maximum: 1e12 }, label,
          },
        } },
      },
    } },
  },
};

/** Validate resolved bindings as well as literals. Never coerce missing data to zero. */
export function chartData(type: unknown, value: unknown): ChartData | undefined {
  if (!chartTypes.includes(type as ChartType) || !value || typeof value !== 'object') return;
  const data = value as ChartData;
  const text = (v: unknown) => typeof v === 'string' && v.length <= 120;
  if (!Array.isArray(data.series) || data.series.length > 8) return;
  if (data.xAxis !== undefined && (!Array.isArray(data.xAxis) || data.xAxis.length > 64 || !data.xAxis.every(text))) return;
  const count = data.series[0]?.data?.length ?? 0;
  if (data.xAxis && data.xAxis.length !== count) return;
  const circular = type === 'pie' || type === 'donut';
  if (circular && data.series.length > 1) return;
  for (const series of data.series) {
    if (!series || !Array.isArray(series.data) || series.data.length > 64 || series.data.length !== count || (series.name !== undefined && !text(series.name))) return;
    for (const point of series.data) {
      if (!point || typeof point.value !== 'number' || !Number.isFinite(point.value) || Math.abs(point.value) > 1e12 || (circular && point.value < 0) || (point.label !== undefined && !text(point.label))) return;
    }
  }
  return data;
}
export const chartLabel = (data: ChartData, index: number) => data.xAxis?.[index] ?? data.series[0]?.data[index]?.label ?? String(index + 1);
export const seriesLabel = (data: ChartData, index: number) => data.series[index]?.name || `Series ${index + 1}`;
