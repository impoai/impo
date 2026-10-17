import SwiftUI

/// Native range selection pauses automatic following while manual scrolling remains available.
struct ResponseSelectionActiveKey: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}
