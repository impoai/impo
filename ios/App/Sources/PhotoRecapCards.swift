import InstantClient
import ManusUI
import PhotoIntelligence
import SwiftUI

struct PhotoRecapReadingCard: View {
    var photo: PhotoRecapReading?
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text(PhotoRecapPresentation.readingTitle(device: PhotoRecapPresentation.currentDevice)).font(AppFont.h3)
            if let photo {
                AssetThumbnail(id: photo.id, side: 360)
                    .aspectRatio(4 / 3, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
                    .overlay { ScanCorners().stroke(.white, style: StrokeStyle(lineWidth: 2, lineCap: .round)).padding(12).accessibilityHidden(true) }
                Text("Just read").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                ForEach(photo.lines, id: \.label) { line in
                    HStack(alignment: .top, spacing: AppSpace.s2) {
                        Text(line.label).font(AppFont.meta).foregroundStyle(InstantStyle.muted).frame(width: 52, alignment: .leading)
                        Text(line.value).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                    }.accessibilityElement(children: .combine)
                }
            } else {
                HStack(spacing: AppSpace.s2) { ProgressView().controlSize(.small); Text("Waiting for the first photos…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            }
        }.accessibilityIdentifier("mine.reading")
    }

    private struct ScanCorners: Shape {
        func path(in rect: CGRect) -> Path {
            var path = Path()
            let length: CGFloat = 22
            for (x, y, dx, dy) in [(rect.minX, rect.minY, 1.0, 1.0), (rect.maxX, rect.minY, -1.0, 1.0),
                                    (rect.minX, rect.maxY, 1.0, -1.0), (rect.maxX, rect.maxY, -1.0, -1.0)] {
                path.move(to: CGPoint(x: x + dx * length, y: y))
                path.addLine(to: CGPoint(x: x, y: y))
                path.addLine(to: CGPoint(x: x, y: y + dy * length))
            }
            return path
        }
    }
}

struct PhotoRecapLibraryCard: View {
    var summary: LifeSummary
    var loadingGroup: String? = nil
    var open: (LifeGroup) -> Void
    var body: some View {
        let device = PhotoRecapPresentation.currentDevice
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text(PhotoRecapPresentation.libraryTitle(device: device)).font(AppFont.h3)
            VStack(alignment: .leading, spacing: 2) {
                Text(summary.library.indexed.formatted()).font(.system(.largeTitle, design: .default, weight: .semibold)).monospacedDigit()
                Text(PhotoRecapPresentation.libraryCount(device: device)).font(AppFont.bodySmall)
                if let first = summary.library.firstDay, let last = summary.library.lastDay {
                    Text(first == last ? first : String(localized: "\(first) to \(last)")).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            }
            ForEach(PhotoRecapPresentation.years(summary.groups)) { year in
                Button { open(year) } label: {
                    HStack(alignment: .center, spacing: AppSpace.s3) {
                        Text(year.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).frame(minWidth: 44, alignment: .leading)
                        HStack(spacing: 4) {
                            ForEach(PhotoRecapPresentation.distinct(year.sampleAssetIDs, limit: 3), id: \.self) { id in
                                AssetThumbnail(id: id, side: 80).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: AppRadii.sm))
                            }
                        }
                        if loadingGroup == year.id { ProgressView().controlSize(.mini) }
                        Spacer(minLength: 0)
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(PressStyle()).disabled(loadingGroup == year.id).accessibilityLabel("\(year.title), \(PhotoCount.text(year.photoCount))")
            }
        }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
            .accessibilityIdentifier("mine.years")
    }
}

struct PhotoRecapStatementRow: View {
    var text: String
    var ids: [String]
    var action: () -> Void
    @ScaledMetric(relativeTo: .body) private var side: CGFloat = 34
    var body: some View {
        Button(action: action) {
            HStack(alignment: .center, spacing: AppSpace.s2) {
                Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                HStack(spacing: -6) {
                    ForEach(PhotoRecapPresentation.statementPhotos(ids), id: \.self) { id in
                        AssetThumbnail(id: id, side: side).frame(width: side, height: side)
                            .clipShape(RoundedRectangle(cornerRadius: 6))
                            .overlay { RoundedRectangle(cornerRadius: 6).stroke(InstantStyle.paperElevated, lineWidth: 1) }
                    }
                }.accessibilityHidden(true)
            }.padding(.vertical, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(PressStyle()).accessibilityHint("Shows the photos behind this")
    }
}

struct PhotoRecapGroupGrid: View {
    var group: LifeGroup
    var loading = false
    var open: (String?) -> Void
    @Environment(\.dynamicTypeSize) private var typeSize
    private var columns: Int { typeSize.isAccessibilitySize ? 2 : 4 }
    var body: some View {
        let grid = PhotoRecapPresentation.grid(ids: group.sampleAssetIDs, total: group.photoCount, columns: columns)
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Button { open(nil) } label: {
                HStack(spacing: AppSpace.s2) {
                    Text(group.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).multilineTextAlignment(.leading)
                    Spacer(minLength: 0)
                    if loading { ProgressView().controlSize(.mini) }
                    Text(group.photoCount.formatted()).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.buttonStyle(PressStyle())
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: columns), spacing: 4) {
                ForEach(grid.photos, id: \.self) { id in
                    Button { open(id) } label: {
                        AssetThumbnail(id: id, side: 120).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: AppRadii.sm))
                    }.buttonStyle(PressStyle()).accessibilityLabel("Photo in \(group.title)")
                }
                if grid.remaining > 0 {
                    Button { open(nil) } label: {
                        InstantStyle.secondary.aspectRatio(1, contentMode: .fit)
                            .overlay { Text("+\(grid.remaining.formatted())").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).minimumScaleFactor(0.6).lineLimit(1).padding(4) }
                            .clipShape(RoundedRectangle(cornerRadius: AppRadii.sm))
                    }.buttonStyle(PressStyle()).accessibilityLabel("\(grid.remaining) more photos in \(group.title)")
                }
            }
        }.disabled(loading)
    }
}
