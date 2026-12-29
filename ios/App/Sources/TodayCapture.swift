import SwiftUI
import InstantClient
import UIKit

/// A non-lazy, unconstrained document, so off-screen cards are included in the render.
struct TodayCaptureDocument: View {
    let date: String
    let briefs: [TodayBrief]
    var pictures: [String: UIImage] = [:]
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s6) {
            HStack { Text(ProductName.current).font(AppFont.h1); Spacer(); Text("\(FeatureNames.moments) · \(date)").font(AppFont.ui) }
            ForEach(briefs) { brief in
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    ImpoLabel(brief.label, icon: TodayPresentation.symbol(brief)).font(AppFont.scaled(18, weight: .medium))
                    TodayBriefBody(brief: brief, exporting: true, pictures: pictures)
                }
            }
            Text("A little perspective, throughout your day. · Impo").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }.padding(AppSpace.s6).frame(width: 430).fixedSize(horizontal: false, vertical: true)
            .foregroundStyle(InstantStyle.ink).background(InstantStyle.paper)
            .environment(\.colorScheme, .light).environment(\.dynamicTypeSize, .large)
    }
}

@MainActor enum TodayCaptureRenderer {
    enum Format { case automatic, pdf, image }

    static func export(date: String, briefs: [TodayBrief], pictures: [String: UIImage] = [:], format: Format = .automatic) throws -> URL {
        guard !briefs.isEmpty, briefs.allSatisfy({ $0.content != nil }) else { throw TodayError.empty }
        let renderer = ImageRenderer(content: TodayCaptureDocument(date: date, briefs: briefs, pictures: pictures))
        renderer.proposedSize = ProposedViewSize(width: 430, height: nil)
        renderer.isOpaque = true
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("TodayCaptures", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        // These are local export files only, never uploaded by the app.
        if let existing = try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.creationDateKey]) {
            for file in existing {
                if let created = try? file.resourceValues(forKeys: [.creationDateKey]).creationDate, Date().timeIntervalSince(created) > 86_400 { try? FileManager.default.removeItem(at: file) }
            }
        }
        var size = CGSize.zero
        renderer.render { renderedSize, _ in size = renderedSize }
        guard size.width > 0, size.height > 0, size.height.isFinite else { throw TodayError.exportFailed }
        let stem = "Impo-Moments-\(date)-\(UUID().uuidString)"
        if format == .image || (format == .automatic && size.height <= 16_000) {
            // Cap peak bitmap allocation while keeping normal briefs at 2x resolution.
            renderer.scale = min(2, sqrt(20_000_000 / (size.width * size.height)), 16_000 / max(size.width, size.height))
            guard let data = renderer.uiImage?.pngData() else { throw TodayError.exportFailed }
            let url = folder.appendingPathComponent(stem + ".png")
            try data.write(to: url, options: [.atomic, .completeFileProtection])
            ListeningDiagnostics.shared.record("today.capture_exported", ["briefs": String(briefs.count), "format": "png", "bytes": String(data.count)])
            return url
        }
        // Very long days use a complete paginated PDF instead of truncating or exhausting bitmap memory.
        let url = folder.appendingPathComponent(stem + ".pdf")
        let pageHeight: CGFloat = 1000
        let pdf = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: size.width, height: pageHeight))
        try pdf.writePDF(to: url) { context in
            renderer.render { size, draw in
                for offset in stride(from: CGFloat(0), to: size.height, by: pageHeight) {
                    context.beginPage(); context.cgContext.saveGState()
                    // ImageRenderer draws in Quartz coordinates; UIKit's PDF context is flipped.
                    // Flip the whole document before taking this page's top-to-bottom slice.
                    context.cgContext.translateBy(x: 0, y: size.height - offset)
                    context.cgContext.scaleBy(x: 1, y: -1)
                    draw(context.cgContext); context.cgContext.restoreGState()
                }
            }
        }
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
        ListeningDiagnostics.shared.record("today.capture_exported", ["briefs": String(briefs.count), "format": "pdf"])
        return url
    }

    static func pictures(in briefs: [TodayBrief], using app: AppModel) async -> [String: UIImage] {
        let scope = app.listeningScope
        let authorization = app.listeningAuthorizationID
        var pictures: [String: UIImage] = [:]
        for media in briefs.flatMap({ $0.content?.cards.flatMap(\.media) ?? [] }) where pictures[media.fileId] == nil {
            guard !Task.isCancelled, scope == app.listeningScope, authorization == app.listeningAuthorizationID else { break }
            guard let url = try? await app.downloadMedia(media),
                  let image = try? await DeliveredImageDecoder.load(url, maximumPixels: 1200) else { continue }
            pictures[media.fileId] = image
        }
        return pictures
    }
}

struct TodayCaptureView: View {
    @Environment(TodayModel.self) private var today
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let route: TodayCaptureRoute
    @State private var date = ""
    @State private var editions: [TodayBrief] = []
    @State private var pictures: [String: UIImage] = [:]
    @State private var url: URL?
    @State private var error: String?
    @State private var busy = true
    private var dates: [String] { Array(Set(today.briefs.map(\.localDate) + [route.date])).sorted(by: >) }
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: AppSpace.s4) {
                    if busy {
                        if route.post == nil { ProgressView("Preparing the full day…").padding(AppSpace.s10) }
                        else { ProgressView().padding(AppSpace.s10) }
                    }
                    if let error { Text(error).padding(AppSpace.s5) }
                    ForEach(editions) { brief in TodayBriefBody(brief: brief, exporting: true, pictures: pictures) }
                }.padding(AppSpace.s5)
            }.background(InstantStyle.paper)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button { dismiss() } label: { ImpoLabel(String(localized: "Close"), icon: "x") }.labelStyle(.iconOnly) }
                    ToolbarItem(placement: .principal) {
                        if route.post == nil {
                            Picker("Capture date", selection: $date) { ForEach(dates, id: \.self) { Text(TodayPresentation.formattedDay($0)).tag($0) } }.pickerStyle(.menu)
                        } else { Text(TodayPresentation.formattedDay(route.date)) }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        if let url { ShareLink(item: url) { ImpoIcon("square.and.arrow.up") }.accessibilityIdentifier("today.capture-share") }
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    if route.post == nil {
                        Text("All posts in Moments for \(TodayPresentation.formattedDay(date.isEmpty ? route.date : date)) · Full-page \(url?.pathExtension.uppercased() ?? String(localized: "capture"))")
                            .font(AppFont.meta).padding(AppSpace.s3).frame(maxWidth: .infinity).background(InstantStyle.paper)
                    }
                }
        }.onAppear { date = route.date }
            .task(id: date) {
                guard !date.isEmpty else { return }
                let selected = date, scope = app.listeningScope
                busy = true; url = nil; error = nil; editions = []; pictures = [:]
                do {
                    let rows = if let post = route.post { [post] } else { try await today.captureDay(selected) }
                    let loaded = await TodayCaptureRenderer.pictures(in: rows, using: app)
                    try Task.checkCancellation()
                    guard selected == date, scope == app.listeningScope else { return }
                    let file = try TodayCaptureRenderer.export(date: selected, briefs: rows, pictures: loaded, format: route.format)
                    editions = rows; pictures = loaded; url = file
                } catch is CancellationError { return }
                catch { self.error = error.localizedDescription }
                busy = false
            }
    }
}
