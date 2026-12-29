import Foundation

/// Resolved chart data shared by native rendering and validation tests.
public struct GeneratedChart: Decodable, Sendable {
    public struct Point: Decodable, Sendable { public let value: Double; public let label: String? }
    public struct Series: Decodable, Sendable { public let name: String?; public let data: [Point] }
    public let xAxis: [String]?
    public let series: [Series]
    public var count: Int { series.first?.data.count ?? 0 }
    public func label(_ index: Int) -> String { xAxis?[index] ?? series.first?.data[index].label ?? String(index + 1) }
    public func name(_ index: Int) -> String { series[index].name.flatMap { $0.isEmpty ? nil : $0 } ?? String(localized: "Series \(String(describing: index + 1))", bundle: .module) }
    public static func parse(type: String, data: Data) -> GeneratedChart? {
        guard ["line", "bar", "pie", "donut"].contains(type),
              let chart = try? JSONDecoder().decode(Self.self, from: data), chart.series.count <= 8,
              chart.xAxis == nil || (chart.xAxis!.count == chart.count && chart.xAxis!.allSatisfy({ $0.utf16.count <= 120 })) else { return nil }
        let circular = type == "pie" || type == "donut"
        guard !circular || chart.series.count <= 1 else { return nil }
        for series in chart.series {
            guard series.data.count <= 64, series.data.count == chart.count, (series.name?.utf16.count ?? 0) <= 120 else { return nil }
            for point in series.data {
                guard point.value.isFinite, abs(point.value) <= 1e12, !circular || point.value >= 0,
                      (point.label?.utf16.count ?? 0) <= 120 else { return nil }
            }
        }
        return chart
    }
}
