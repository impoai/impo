import UIKit
import InstantClient
import AGenUI
import DGCharts

/// Uses the same native chart engine and data layout as AGenUI's Chart example.
/// The host owns paint and selection; chart gestures never dispatch agent actions.
final class GeneratedChartComponent: Component, @preconcurrency ChartViewDelegate {
    private var chart: ChartViewBase?
    private let viewport = UIScrollView()
    private let detail = UILabel()
    private var model: GeneratedChart?
    private var kind = "line"
    private var selected: (series: Int, point: Int)?

    init(componentId: String, properties: [String: Any]) {
        super.init(componentId: componentId, componentType: "Chart", properties: properties)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func createView() {
        super.createView()
        detail.font = .preferredFont(forTextStyle: .caption1)
        detail.adjustsFontForContentSizeCategory = true
        detail.numberOfLines = 2
        viewport.alwaysBounceVertical = false
        addSubview(viewport)
        viewport.addSubview(detail)
        let tap = UITapGestureRecognizer(target: self, action: #selector(inspectPoint(_:)))
        tap.cancelsTouchesInView = false
        addGestureRecognizer(tap)
        render()
    }
    override func updateProperties(_ diff: [String: DiffValue]) { super.updateProperties(diff); render() }
    override func layoutSubviews() {
        super.layoutSubviews()
        viewport.frame = bounds
        // A very short authored frame stays short. Keep its chart readable by
        // scrolling inside that frame instead of painting over the next node.
        let height = max(160, bounds.height)
        let footer = min(56, max(28, detail.font.lineHeight * 2))
        viewport.contentSize = CGSize(width: bounds.width, height: height)
        chart?.frame = CGRect(x: 0, y: 0, width: bounds.width, height: height - footer)
        detail.frame = chart == nil ? bounds : CGRect(x: 0, y: height - footer, width: bounds.width, height: footer)
        if let cartesian = chart as? BarLineChartViewBase {
            let count = max(2, min(5, Int((height - footer - 64) / max(24, cartesian.leftAxis.labelFont.lineHeight * 1.5))))
            if cartesian.leftAxis.labelCount != count {
                cartesian.leftAxis.setLabelCount(count, force: true)
                cartesian.notifyDataSetChanged()
            }
        }
    }
    private func color(_ key: String, fallback: UIColor) -> UIColor {
        guard let styles = properties["styles"] as? [String: Any], let raw = styles[key] as? String,
              case let .color(value) = CSSPropertyParser.parseColor(raw) else { return fallback }
        return value
    }
    private func render() {
        guard detail.superview != nil else { return }
        let nextKind = properties["chartType"] as? String ?? ""
        if nextKind != kind { selected = nil }; kind = nextKind
        let bytes = (properties["data"] as? [String: Any]).flatMap { try? JSONSerialization.data(withJSONObject: $0) }
        model = bytes.flatMap { GeneratedChart.parse(type: kind, data: $0) }
        chart?.removeFromSuperview(); chart = nil
        let text = color("color", fallback: .label), grid = color("chart-grid-color", fallback: .separator)
        detail.textColor = text
        guard let model else { detail.text = String(localized: "Chart data is unavailable."); return }
        guard model.count > 0 else { detail.text = String(localized: "No chart data."); return }
        let circular = kind == "pie" || kind == "donut"
        if circular && model.series[0].data.allSatisfy({ $0.value == 0 }) { detail.text = String(localized: "No positive values to display."); return }
        let colors = (1...8).map { color("chart-series-\($0)-color", fallback: .systemBlue) }
        let view: ChartViewBase
        if circular {
            let pie = PieChartView()
            let entries = model.series[0].data.enumerated().map { PieChartDataEntry(value: $0.element.value, label: model.label($0.offset)) }
            let set = PieChartDataSet(entries: entries, label: "")
            set.colors = colors; set.drawValuesEnabled = false; set.sliceSpace = 2
            pie.data = PieChartData(dataSet: set)
            pie.drawHoleEnabled = kind == "donut"; pie.holeRadiusPercent = 0.58; pie.holeColor = .clear
            pie.transparentCircleRadiusPercent = 0.58
            pie.drawEntryLabelsEnabled = false; pie.rotationEnabled = false; pie.drawCenterTextEnabled = false
            view = pie
        } else {
            let cartesian: BarLineChartViewBase
            if kind == "bar" {
                let bar = BarChartView()
                let width = 0.8 / Double(model.series.count)
                let sets = model.series.enumerated().map { index, series in
                    let entries = series.data.enumerated().map { BarChartDataEntry(x: Double($0.offset) - 0.4 + (Double(index) + 0.5) * width, y: $0.element.value) }
                    let set = BarChartDataSet(entries: entries, label: model.name(index))
                    set.colors = [colors[index]]; set.drawValuesEnabled = false
                    return set
                }
                let data = BarChartData(dataSets: sets); data.barWidth = width * 0.9
                bar.data = data; cartesian = bar
            } else {
                let line = LineChartView()
                let sets = model.series.enumerated().map { index, series in
                    let entries = series.data.enumerated().map { ChartDataEntry(x: Double($0.offset), y: $0.element.value) }
                    let set = LineChartDataSet(entries: entries, label: model.name(index))
                    set.colors = [colors[index]]; set.circleColors = [colors[index]]
                    set.lineWidth = 2; set.circleRadius = 3; set.drawCircleHoleEnabled = false; set.drawValuesEnabled = false
                    return set
                }
                line.data = LineChartData(dataSets: sets); cartesian = line
            }
            cartesian.rightAxis.enabled = false; cartesian.dragEnabled = false
            cartesian.setScaleEnabled(false); cartesian.doubleTapToZoomEnabled = false
            cartesian.xAxis.labelPosition = .bottom; cartesian.xAxis.granularity = 1
            cartesian.xAxis.axisMinimum = -0.5; cartesian.xAxis.axisMaximum = Double(model.count) - 0.5
            cartesian.xAxis.valueFormatter = GeneratedChartCategoryFormatter(labels: (0..<model.count).map(model.label))
            cartesian.xAxis.setLabelCount(min(5, model.count), force: false)
            cartesian.xAxis.labelTextColor = text; cartesian.xAxis.axisLineColor = grid; cartesian.xAxis.drawGridLinesEnabled = false
            cartesian.xAxis.labelFont = .preferredFont(forTextStyle: .caption2)
            let values = model.series.flatMap { $0.data.map(\.value) }
            let low = min(0, values.min() ?? 0), high = max(0, values.max() ?? 0)
            cartesian.leftAxis.axisMinimum = low; cartesian.leftAxis.axisMaximum = high == low ? low + 1 : high
            cartesian.leftAxis.labelTextColor = text; cartesian.leftAxis.gridColor = grid; cartesian.leftAxis.drawAxisLineEnabled = false
            cartesian.leftAxis.labelFont = .preferredFont(forTextStyle: .caption2)
            cartesian.leftAxis.valueFormatter = GeneratedChartAxisFormatter()
            cartesian.leftAxis.setLabelCount(5, force: false)
            view = cartesian
        }
        view.chartDescription.enabled = false; view.delegate = self
        // The component handles taps; the enclosing card owns every drag gesture.
        view.isUserInteractionEnabled = false
        view.legend.textColor = text; view.legend.font = .preferredFont(forTextStyle: .caption2)
        view.legend.wordWrapEnabled = true; view.legend.drawInside = false
        view.legend.enabled = !circular || model.count <= 8
        view.noDataText = String(localized: "No chart data."); view.noDataTextColor = text; view.backgroundColor = .clear
        view.accessibilityLabel = (properties["accessibility"] as? [String: Any])?["label"] as? String ?? String(localized: "\(kind.capitalized) chart")
        view.accessibilityValue = model.series.enumerated().map { index, series in
            model.name(index) + ": " + series.data.enumerated().map { model.label($0.offset) + " " + Self.number($0.element.value) }.joined(separator: ", ")
        }.joined(separator: ". ")
        viewport.insertSubview(view, belowSubview: detail); chart = view
        updateDetail(); setNeedsLayout()
    }
    private static func number(_ value: Double) -> String { value.formatted(.number.precision(.significantDigits(1...12))) }
    @objc private func inspectPoint(_ gesture: UITapGestureRecognizer) {
        guard let chart else { return }
        let point = gesture.location(in: chart)
        guard chart.bounds.contains(point) else { return }
        chart.highlightValue(chart.getHighlightByTouchPoint(point), callDelegate: true)
    }
    private func updateDetail() {
        guard let model, let selected, model.series.indices.contains(selected.series), model.series[selected.series].data.indices.contains(selected.point) else {
            detail.text = String(localized: "Tap a point to inspect its value."); return
        }
        detail.text = "\(model.name(selected.series)) · \(model.label(selected.point)): \(Self.number(model.series[selected.series].data[selected.point].value))"
    }
    func chartValueSelected(_ chartView: ChartViewBase, entry: ChartDataEntry, highlight: Highlight) {
        selected = (highlight.dataSetIndex, Int(highlight.x.rounded())); updateDetail()
    }
    func chartValueNothingSelected(_ chartView: ChartViewBase) { selected = nil; updateDetail() }
}

private final class GeneratedChartAxisFormatter: AxisValueFormatter {
    func stringForValue(_ value: Double, axis: AxisBase?) -> String {
        value.formatted(.number.notation(.compactName).precision(.significantDigits(1...3)))
    }
}

private final class GeneratedChartCategoryFormatter: AxisValueFormatter {
    let labels: [String]
    init(labels: [String]) { self.labels = labels }
    func stringForValue(_ value: Double, axis: AxisBase?) -> String {
        let index = Int(value.rounded())
        return labels.indices.contains(index) ? labels[index] : ""
    }
}
