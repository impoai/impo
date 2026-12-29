import { t, interfaceLanguage } from "./i18n/runtime";
import { useId, useLayoutEffect, useState } from "react";
import type { ComponentSnapshot } from "@impoai/agenui-web";
import { HStack, VStack, Text } from "./ui";
import { chartData, chartLabel, seriesLabel } from "../../contracts/generated-ui/chart";
import { layoutNumber } from "./generated-ui-session";
import { chartAxis } from "./chart-axis";

const palette = ["blue", "orange", "purple", "green", "pink", "cyan", "red", "teal"].map(name => `var(--color-data-categorical-${name})`);
const format = (n: number) => n.toLocaleString(interfaceLanguage(), { maximumSignificantDigits: 12 });
const tick = (n: number) => n.toLocaleString(interfaceLanguage(), { notation: "compact", maximumSignificantDigits: 3 });
const ink = "var(--color-text-primary)", grid = "var(--color-data-neutral)";

/** Vector charts share the app DOM, its theme and the card's local data model. */
export function GeneratedChart({ node }: { node: ComponentSnapshot }) {
  const id = useId();
  const [selected, select] = useState<[number, number] | undefined>();
  // The plot takes the height left after the legend and the inspection line are laid out, so
  // neither is ever pushed out of the chart's box (a fixed reservation clipped them).
  const [plotArea, setPlotArea] = useState<HTMLDivElement | null>(null);
  const [plotHeight, setPlotHeight] = useState<number>();
  useLayoutEffect(() => {
    const element = plotArea;
    if (!element) return;
    const update = () => setPlotHeight(Math.floor(element.getBoundingClientRect().height) || undefined);
    update();
    const observer = new ResizeObserver(update);
    observer.observe(element);
    return () => observer.disconnect();
  }, [plotArea]);
  const data = chartData(node.chartType, node.data);
  if (!data) return <Text type="supporting">{t("generatedUiChart.chartDataUnavailable")}</Text>;
  const count = data.series[0]?.data.length ?? 0;
  if (!count) return <Text type="supporting">{t("generatedUiChart.noChartData")}</Text>;
  const circular = node.chartType === "pie" || node.chartType === "donut";
  const total = data.series[0].data.reduce((sum, p) => sum + p.value, 0);
  if (circular && total === 0) return <Text type="supporting">{t("generatedUiChart.noPositiveValuesDisplay")}</Text>;
  const width = Math.max(160, layoutNumber(node.styles?.width) || 360);
  const allocatedHeight = node.styles?.height === undefined ? 320 : layoutNumber(node.styles.height);
  const compact = allocatedHeight < 220;
  const height = Math.max(48, plotHeight ?? allocatedHeight - (compact ? 40 : 80));
  const left = 54, right = width - 14, top = 12, bottom = height - (compact ? 22 : 36);
  const values = data.series.flatMap(s => s.data.map(p => p.value));
  const { low, high, ticks: allTicks } = chartAxis(values);
  const ticks = height < 100 ? allTicks.filter((_, i) => i === 0 || i === allTicks.length - 1) : allTicks;
  const range = high - low;
  const y = (value: number) => bottom - (value - low) / range * (bottom - top);
  const x = (index: number) => left + (index + 0.5) / count * (right - left);
  const description = (series: number, point: number) => t("generatedUiChart.valueOthervalueLastvalue", { value: seriesLabel(data, series), otherValue: chartLabel(data, point), lastValue: format(data.series[series].data[point].value) });
  const detail = selected && data.series[selected[0]]?.data[selected[1]] ? description(...selected) : t("generatedUiChart.selectPointInspectItsValue");
  const label = (node.accessibility as { label?: string } | undefined)?.label ?? t("generatedUiChart.kind", { type: String(node.chartType) });
  const points = data.series.flatMap((series, s) => series.data.map((_, p) => description(s, p))).join(". ");
  let angle = -Math.PI / 2;
  const radius = Math.min(width, height) * 0.43, cx = width / 2, cy = height / 2;
  const legend = circular ? (count <= 8 ? data.series[0].data.map((_, p) => chartLabel(data, p)) : []) : data.series.map((_, s) => seriesLabel(data, s));
  return (
    <VStack gap={compact ? 1 : 2} style={{ width: "100%", height: "100%", minHeight: 0, overflow: "hidden" }}>
      <div ref={setPlotArea} style={{ flex: "1 1 0", minHeight: 48, width: "100%" }}>
      <svg width="100%" height={height} viewBox={`0 0 ${width} ${height}`} role="group" aria-label={label} aria-describedby={`${id}-description`} style={{ width: "100%", height, flexShrink: 0, overflow: "visible", color: ink, fontFamily: "inherit", fontSize: "var(--font-size-xsm)" }}>
        <desc id={`${id}-description`}>{points}</desc>
        {!circular && <>
          {ticks.map((value, i) => <g key={i} aria-hidden="true">
            <line x1={left} x2={right} y1={y(value)} y2={y(value)} stroke={grid} strokeOpacity={0.25} />
            <text x={left - 8} y={y(value)} textAnchor="end" dominantBaseline="middle" fill={ink}>{tick(value)}</text>
          </g>)}
          {data.series[0].data.map((_, p) => p % Math.max(1, Math.ceil(count / 4)) === 0 && <text key={p} x={x(p)} y={height - (compact ? 6 : 12)} textAnchor="middle" fill={ink} aria-hidden="true">
            <title>{chartLabel(data, p)}</title>{chartLabel(data, p).length > 10 ? `${chartLabel(data, p).slice(0, 9)}…` : chartLabel(data, p)}
          </text>)}
          {node.chartType === "line" && data.series.map((series, s) => <polyline key={s} points={series.data.map((p, i) => `${x(i)},${y(p.value)}`).join(" ")} fill="none" stroke={palette[s]} strokeWidth={2} aria-hidden="true" />)}
          {data.series.flatMap((series, s) => series.data.map((point, p) => {
            const events = { tabIndex: 0, role: "img", "aria-label": description(s, p), onFocus: () => select([s, p]), onPointerEnter: () => select([s, p]), onClick: () => select([s, p]) };
            if (node.chartType === "bar") {
              const step = (right - left) / count, bar = step * 0.8 / data.series.length;
              return <rect key={`${s}-${p}`} {...events} x={x(p) - step * 0.4 + s * bar} y={Math.min(y(0), y(point.value))} width={bar * 0.9} height={Math.abs(y(point.value) - y(0)) || 1} fill={palette[s]}><title>{description(s, p)}</title></rect>;
            }
            return <circle key={`${s}-${p}`} {...events} cx={x(p)} cy={y(point.value)} r={selected?.[0] === s && selected[1] === p ? 5 : 3.5} fill={palette[s]} stroke="var(--color-background-surface)" strokeWidth={1}><title>{description(s, p)}</title></circle>;
          }))}
        </>}
        {circular && data.series[0].data.map((point, p) => {
          const start = angle, sweep = point.value / total * Math.PI * 2;
          angle += sweep;
          if (point.value === 0) return null;
          const events = { tabIndex: 0, role: "img", "aria-label": description(0, p), onFocus: () => select([0, p]), onPointerEnter: () => select([0, p]), onClick: () => select([0, p]) };
          if (sweep >= Math.PI * 2 - 1e-10) return <circle key={p} {...events} cx={cx} cy={cy} r={radius} fill={palette[p % 8]}><title>{description(0, p)}</title></circle>;
          const path = `M ${cx} ${cy} L ${cx + Math.cos(start) * radius} ${cy + Math.sin(start) * radius} A ${radius} ${radius} 0 ${sweep > Math.PI ? 1 : 0} 1 ${cx + Math.cos(angle) * radius} ${cy + Math.sin(angle) * radius} Z`;
          return <path key={p} {...events} d={path} fill={palette[p % 8]} stroke="var(--color-background-surface)" strokeWidth={1}><title>{description(0, p)}</title></path>;
        })}
        {node.chartType === "donut" && <circle cx={cx} cy={cy} r={radius * 0.58} fill="var(--color-background-surface)" pointerEvents="none" aria-hidden="true" />}
      </svg>
      </div>
      <HStack gap={3} style={{ flexWrap: "wrap", flexShrink: 0 }}>
        {legend.map((name, i) => <Text key={i} type="supporting" maxLines={1}><svg style={{ width: '0.7em', height: '0.7em', display: 'inline-block', verticalAlign: 'middle' }} aria-hidden="true"><rect width="100%" height="100%" fill={palette[i]} /></svg> {name}</Text>)}
      </HStack>
      <div style={{ flexShrink: 0 }}><Text type="supporting" maxLines={compact ? 1 : 2}>{detail}</Text></div>
    </VStack>
  );
}
