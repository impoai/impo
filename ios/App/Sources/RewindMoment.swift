import SwiftUI
import Observation
import InstantClient

struct RewindMoment: Equatable, Identifiable {
    static let prefix = "ai.impo://rewind/"

    let noteID: String
    let at: Date

    var id: String { "\(noteID)@\(at.timeIntervalSinceReferenceDate)" }

    init(noteID: String, at: Date) {
        self.noteID = noteID; self.at = at
    }

    init?(_ url: URL) {
        guard url.scheme?.lowercased() == "ai.impo", let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.host?.lowercased() == "rewind" else { return nil }
        let path = components.path.split(separator: "/", omittingEmptySubsequences: true)
        guard path.count == 1, let note = UUID(uuidString: String(path[0])),
              let value = components.queryItems?.first(where: { $0.name.lowercased() == "at" })?.value,
              let at = Self.time(value) else { return nil }
        self.init(noteID: note.uuidString.lowercased(), at: at)
    }

    static func time(_ value: String) -> Date? {
        let text = value.trimmingCharacters(in: .whitespaces).uppercased()
        return ServerDate.parse(text) ?? ServerDate.parse(text.replacingOccurrences(of: " ", with: "+"))
    }

    static func links(in markdown: String) -> [String: RewindMoment] {
        guard markdown.contains(prefix) else { return [:] }
        var links: [String: RewindMoment] = [:]
        var rest = Substring(markdown)
        while let open = rest.range(of: "](") {
            let target = rest[open.upperBound...].drop { $0 == " " }
            guard target.hasPrefix(prefix) else { rest = rest[open.upperBound...]; continue }
            guard let close = target.firstIndex(of: ")") else { break }
            if let url = URL(string: target[..<close].trimmingCharacters(in: .whitespaces)), let moment = RewindMoment(url) {
                links[url.absoluteString.lowercased()] = moment
            }
            rest = rest[rest.index(after: close)...]
        }
        return links
    }
}

@MainActor @Observable
final class RewindMomentRoute {
    var opened: RewindMoment?

    func open(_ moment: RewindMoment) {
        Haptics.tap()
        opened = moment
    }
}

struct RewindMomentPresenter: ViewModifier {
    @Bindable var route: RewindMomentRoute

    func body(content: Content) -> some View {
        content.fullScreenCover(item: $route.opened) { RewindMomentReader(moment: $0).swipeToDismiss() }
    }
}

struct RewindMomentReader: View {
    let moment: RewindMoment
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let model = listening.notes
        NavigationStack { EchoTranscriptReader(model: model, id: moment.noteID, moment: moment) }
            .task { await model.open(moment.noteID, transcription: true) }
            .syncs([SyncResource.rewind]) { await model.open(moment.noteID, transcription: true) }
            .onChange(of: model.contextID) { _, _ in dismiss() }
            .background(InstantStyle.paper)
            .tint(InstantStyle.forest)
    }
}
