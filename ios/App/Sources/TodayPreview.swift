#if DEBUG
import Foundation
import UIKit
import InstantClient

/// Explicit UI-test fixtures, never used by a signed-in production feed.
enum TodayPreview {
    static let briefs: [TodayBrief] = {
        let days = ["2026-09-28", "2026-09-27"]
        let rows: [[String: Any]] = days.enumerated().flatMap { day, date in
            ["evening", "morning"].enumerated().map { index, kind in
                let cards: [[String: Any]] = [
                    ["id": String(format: "%024x", day * 10 + index * 3 + 1), "starred": true, "style": "plan", "eyebrow": "A little room to focus", "title": "Leave some space for the work that matters.", "body": "Your notes mention a project you want to finish this week. A short, uninterrupted window could help you take the next step.", "bullets": ["Choose one small outcome.", "Keep the next step close to your original notes."], "sourceIds": [], "links": []],
                    ["id": String(format: "%024x", day * 10 + index * 3 + 2), "style": "reflection", "eyebrow": "Worth carrying forward", "title": "The small details are still here.", "body": "Moments is a place to return to what you noticed, without having to remember every conversation. Earlier editions stay in this timeline.", "bullets": [], "sourceIds": [], "links": []],
                    ["id": String(format: "%024x", day * 10 + index * 3 + 3), "style": "discovery", "eyebrow": "For tomorrow", "title": "An open question, without an invented answer.", "body": "What would make tomorrow a little easier? Bring the question back to your conversation when you are ready.", "bullets": ["This is an explicit UI preview, not personal data."], "sourceIds": [], "links": []],
                ]
                return ["id": "preview-\(day)-\(index)", "localDate": date, "timeZone": "Asia/Shanghai", "kind": kind, "label": "Impo", "origin": "impo", "scheduledAt": "\(date)T12:00:00Z", "createdAt": "\(date)T12:00:00Z", "completedAt": "\(date)T12:00:30Z", "status": "completed", "content": ["cards": cards], "inputCutoff": "\(date)T12:00:00Z", "inputTruncated": false, "sources": []]
            }
        }
        return (try? JSONDecoder().decode([TodayBrief].self, from: JSONSerialization.data(withJSONObject: [eveningPicture] + rows))) ?? []
    }()

    static let pictureFileID = "preview-moments-evening-picture"

    private static var eveningPicture: [String: Any] {
        let media: [[String: Any]] = [["fileId": pictureFileID, "mediaType": "image/png", "alt": "A woodblock-style evening scene: a path along a blue river, a rising orange sun and a small boat at the shore, signed Impo 2026.09.28.", "width": 1024, "height": 1280]]
        let card: [String: Any] = [
            "id": String(format: "%024x", 99), "kind": "update", "type": "recap", "style": "reflection", "eyebrow": "Ukiyo-e woodblock",
            "title": "The long walk home, in blue",
            "body": "Today had three moments that stood out: the early call you finished before breakfast, the long walk by the river after work, and the plan you made for the weekend. The call became the rising sun, the walk became the path along the water, and the weekend plan is the small boat waiting at the shore. Ukiyo-e suits a day of calm, clear steps: flat colour, bold lines and a soft gradient in the evening sky. I signed and dated it in the lower right.",
            "bullets": [String](), "sourceIds": [String](), "links": [[String: String]](), "media": media,
        ]
        let content: [String: Any] = ["cards": [card]]
        return ["id": "preview-moments-2026-09-28", "localDate": "2026-09-28", "timeZone": "Asia/Shanghai", "kind": "moments-2026-09-28", "label": "Impo", "origin": "impo",
                "scheduledAt": "2026-09-28T13:12:00Z", "createdAt": "2026-09-28T13:12:00Z", "completedAt": "2026-09-28T13:14:00Z", "status": "completed",
                "content": content, "inputCutoff": "2026-09-28T13:00:00Z", "inputTruncated": false, "sources": [[String: Any]]()]
    }

    @MainActor static func mediaFile(_ media: TodayMedia) throws -> URL? {
        guard media.fileId == pictureFileID, ProcessInfo.processInfo.arguments.contains("--today-preview") else { return nil }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("TodayPreview", isDirectory: true)
        let url = folder.appendingPathComponent(media.fileName)
        if FileManager.default.fileExists(atPath: url.path) { return url }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        guard let data = picture().pngData() else { throw CocoaError(.fileWriteUnknown) }
        try data.write(to: url, options: .atomic)
        return url
    }

    @MainActor private static func picture() -> UIImage {
        let size = CGSize(width: 1024, height: 1280)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            let colors = [UIColor(red: 0.12, green: 0.23, blue: 0.37, alpha: 1).cgColor, UIColor(red: 0.91, green: 0.85, blue: 0.71, alpha: 1).cgColor]
            if let sky = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors as CFArray, locations: [0, 0.62]) {
                cg.drawLinearGradient(sky, start: .zero, end: CGPoint(x: 0, y: size.height * 0.62), options: [.drawsAfterEndLocation])
            }
            UIColor(red: 0.88, green: 0.57, blue: 0.30, alpha: 1).setFill()
            cg.fillEllipse(in: CGRect(x: 610, y: 300, width: 220, height: 220))
            let hills = UIBezierPath()
            hills.move(to: CGPoint(x: 0, y: 760))
            hills.addCurve(to: CGPoint(x: 1024, y: 700), controlPoint1: CGPoint(x: 300, y: 600), controlPoint2: CGPoint(x: 700, y: 820))
            hills.addLine(to: CGPoint(x: 1024, y: 1280)); hills.addLine(to: CGPoint(x: 0, y: 1280)); hills.close()
            UIColor(red: 0.16, green: 0.33, blue: 0.40, alpha: 1).setFill(); hills.fill()
            let river = UIBezierPath()
            river.move(to: CGPoint(x: 0, y: 900))
            river.addCurve(to: CGPoint(x: 1024, y: 860), controlPoint1: CGPoint(x: 350, y: 820), controlPoint2: CGPoint(x: 650, y: 980))
            river.addLine(to: CGPoint(x: 1024, y: 1280)); river.addLine(to: CGPoint(x: 0, y: 1280)); river.close()
            UIColor(red: 0.20, green: 0.42, blue: 0.62, alpha: 1).setFill(); river.fill()
            UIColor(red: 0.95, green: 0.93, blue: 0.86, alpha: 0.85).setStroke()
            for row in 0..<6 {
                let wave = UIBezierPath()
                let y = 960 + CGFloat(row) * 48
                wave.move(to: CGPoint(x: 40, y: y))
                for step in 0..<8 { wave.addQuadCurve(to: CGPoint(x: 40 + CGFloat(step + 1) * 120, y: y), controlPoint: CGPoint(x: 100 + CGFloat(step) * 120, y: y - 22)) }
                wave.lineWidth = 5; wave.stroke()
            }
            let boat = UIBezierPath()
            boat.move(to: CGPoint(x: 220, y: 880)); boat.addLine(to: CGPoint(x: 380, y: 880)); boat.addLine(to: CGPoint(x: 340, y: 910)); boat.addLine(to: CGPoint(x: 250, y: 910)); boat.close()
            UIColor(red: 0.13, green: 0.12, blue: 0.11, alpha: 1).setFill(); boat.fill()
            let signature = NSAttributedString(string: "Impo  2026.09.28", attributes: [
                .font: UIFont(name: "Georgia-Italic", size: 34) ?? UIFont.italicSystemFont(ofSize: 34),
                .foregroundColor: UIColor(red: 0.95, green: 0.93, blue: 0.86, alpha: 1),
            ])
            signature.draw(at: CGPoint(x: size.width - signature.size().width - 48, y: size.height - 84))
        }
    }
}
#endif
