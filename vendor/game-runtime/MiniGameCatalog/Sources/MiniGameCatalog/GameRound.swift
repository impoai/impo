import CoreFoundation
import Foundation

public struct GameRound: Sendable {
    public private(set) var score: Int?

    public init() {}

    public mutating func finish(_ details: [AnyHashable: Any]) -> Int? {
        guard score == nil, details.count == 1, let value = details["score"] as? NSNumber,
              CFGetTypeID(value) != CFBooleanGetTypeID(),
              let points = Int(exactly: value.doubleValue), (0...999_999_999).contains(points)
        else { return nil }
        score = points
        return points
    }
}
