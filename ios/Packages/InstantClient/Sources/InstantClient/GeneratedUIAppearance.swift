import Foundation

/// Adapt immutable history to the host theme without changing form data or actions.
public enum GeneratedUIAppearance {
    public static func document(_ document: String) -> String {
        document.split(separator: "\n").map { line in
            guard var message = try? JSONSerialization.jsonObject(with: Data(line.utf8)) as? [String: Any],
                  var update = message["updateComponents"] as? [String: Any],
                  let components = update["components"] as? [[String: Any]] else { return String(line) }
            var labels: [String: String] = [:]
            let byId = Dictionary(components.compactMap { component -> (String, [String: Any])? in
                guard let id = component["id"] as? String else { return nil }; return (id, component)
            }, uniquingKeysWith: { first, _ in first })
            for component in components where component["component"] as? String == "Button" {
                var queue = [component["child"] as? String].compactMap { $0 }
                var seen = Set<String>()
                while let id = queue.popLast() {
                    guard seen.insert(id).inserted else { continue }
                    labels[id] = component["variant"] as? String == "borderless" ? "link" : "onPrimary"
                    if let child = byId[id]?["child"] as? String { queue.append(child) }
                    queue.append(contentsOf: byId[id]?["children"] as? [String] ?? [])
                }
            }
            update["components"] = components.map { component in
                var result = component
                var styles = resolvedDimensions((component["styles"] as? [String: Any] ?? [:]).filter {
                    !$0.key.lowercased().contains("color") && !["background-image", "filter"].contains($0.key)
                })
                let kind = component["component"] as? String
                if ["Text", "RichText", "Icon"].contains(kind ?? "") {
                    styles["color"] = token(labels[component["id"] as? String ?? ""] ?? (component["variant"] as? String == "caption" ? "muted" : "text"))
                }
                if kind == "Button", component["variant"] as? String == "borderless" { styles["background-color"] = token("clear") }
                if kind == "RichText", let text = component["text"] {
                    result["text"] = ["call": "impoRichText", "args": ["text": text]]
                }
                result["styles"] = styles
                return result
            }
            message["updateComponents"] = update
            guard let bytes = try? JSONSerialization.data(withJSONObject: message, options: [.sortedKeys]) else { return String(line) }
            return String(decoding: bytes, as: UTF8.self)
        }.joined(separator: "\n")
    }
    private static func token(_ name: String) -> [String: Any] { ["call": "token", "args": ["name": "Impo_\(name)"]] }
    /// Match CSS absolute min/max constraints before AGenUI sizes the parent.
    public static func resolvedDimensions(_ input: [String: Any]) -> [String: Any] {
        var styles = input
        func length(_ value: Any?) -> Double? {
            guard let value else { return nil }
            let text = String(describing: value)
            guard text.range(of: #"^\d+(\.\d+)?(px)?$"#, options: .regularExpression) != nil,
                  let number = Double(text.replacingOccurrences(of: "px", with: "")), number.isFinite else { return nil }
            return number
        }
        for axis in ["width", "height"] {
            guard let value = length(styles[axis]) else { continue }
            let resolved = max(length(styles["min-\(axis)"]) ?? 0, min(length(styles["max-\(axis)"]) ?? .infinity, value))
            if resolved != value {
                styles[axis] = "\(resolved.formatted(.number.locale(Locale(identifier: "en_US_POSIX")).grouping(.never).precision(.fractionLength(0...12))))px"
            }
        }
        return styles
    }
    public static func richText(_ text: String) -> String {
        // Legacy validated markup permits color attributes but no CSS. Strip
        // only those attributes, keeping formatting, URLs and image colors.
        text.replacingOccurrences(of: #"(?i)(<[^>]+?)\s+color\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)"#, with: "$1", options: .regularExpression)
    }
}
