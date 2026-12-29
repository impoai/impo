import SwiftUI

struct FileType: Equatable, Sendable {
    let id: String
    let color: UInt32
    let icon: String
    let extensions: [String]
    let mediaTypes: [String]

    static let types: [FileType] = [
        FileType(id: "pdf", color: 0xD93025, icon: "file-text",
                 extensions: ["pdf"],
                 mediaTypes: ["application/pdf"]),
        FileType(id: "document", color: 0x1A73E8, icon: "file-text",
                 extensions: ["doc", "docx", "docm", "dot", "dotx", "odt", "rtf", "pages", "wpd"],
                 mediaTypes: ["application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.*",
                              "application/vnd.ms-word.*", "application/vnd.oasis.opendocument.text", "application/rtf",
                              "text/rtf", "application/vnd.apple.pages"]),
        FileType(id: "spreadsheet", color: 0x188038, icon: "file-spreadsheet",
                 extensions: ["xls", "xlsx", "xlsm", "xlsb", "csv", "tsv", "ods", "numbers"],
                 mediaTypes: ["application/vnd.ms-excel", "application/vnd.ms-excel.*",
                              "application/vnd.openxmlformats-officedocument.spreadsheetml.*",
                              "application/vnd.oasis.opendocument.spreadsheet", "text/csv", "text/tab-separated-values",
                              "application/vnd.apple.numbers"]),
        FileType(id: "presentation", color: 0xE37400, icon: "presentation",
                 extensions: ["ppt", "pptx", "pptm", "pps", "ppsx", "odp", "key"],
                 mediaTypes: ["application/vnd.ms-powerpoint", "application/vnd.ms-powerpoint.*",
                              "application/vnd.openxmlformats-officedocument.presentationml.*",
                              "application/vnd.oasis.opendocument.presentation", "application/vnd.apple.keynote"]),
        FileType(id: "image", color: 0x8E24AA, icon: "file-image",
                 extensions: ["png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff",
                              "svg", "ico", "dng", "psd"],
                 mediaTypes: ["image/*"]),
        FileType(id: "video", color: 0xD81B60, icon: "file-video",
                 extensions: ["mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "3gp", "mpeg", "mpg"],
                 mediaTypes: ["video/*"]),
        FileType(id: "audio", color: 0x00897B, icon: "file-audio",
                 extensions: ["mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "aiff", "aif", "amr", "wma", "caf"],
                 mediaTypes: ["audio/*"]),
        FileType(id: "archive", color: 0x795548, icon: "file-archive",
                 extensions: ["zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso", "dmg"],
                 mediaTypes: ["application/zip", "application/x-zip-compressed", "application/vnd.rar",
                              "application/x-rar-compressed", "application/x-7z-compressed", "application/x-tar",
                              "application/gzip", "application/x-gzip", "application/x-bzip2", "application/x-xz",
                              "application/zstd"]),
        FileType(id: "code", color: 0x3F51B5, icon: "file-code",
                 extensions: ["js", "mjs", "cjs", "jsx", "ts", "tsx", "py", "swift", "kt", "kts", "java", "c", "h",
                              "cc", "cpp", "hpp", "m", "mm", "cs", "go", "rs", "rb", "php", "sh", "zsh", "bash",
                              "html", "htm", "css", "scss", "json", "yaml", "yml", "toml", "xml", "sql", "ipynb",
                              "lua", "dart", "r", "scala", "vue", "svelte"],
                 mediaTypes: ["application/json", "application/javascript", "text/javascript", "application/xml",
                              "text/xml", "text/html", "text/css", "application/x-sh", "application/sql",
                              "application/yaml", "application/x-yaml", "application/x-python", "text/x-*"]),
        FileType(id: "text", color: 0x5F6368, icon: "file-text",
                 extensions: ["txt", "md", "markdown", "log", "rst", "tex", "srt", "vtt"],
                 mediaTypes: ["text/*"]),
    ]

    static let fallback = FileType(id: "other", color: 0x80868B, icon: "file", extensions: [], mediaTypes: [])

    static func lookup(name: String, mediaType: String) -> FileType {
        let segment = name.split(omittingEmptySubsequences: false) { $0 == "/" || $0 == "\\" }.last ?? ""
        if let dot = segment.lastIndex(of: "."), dot != segment.startIndex {
            let ext = segment[segment.index(after: dot)...].lowercased()
            if let type = types.first(where: { $0.extensions.contains(ext) }) { return type }
        }

        let media = mediaType.prefix { $0 != ";" }.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return types.first { type in
            type.mediaTypes.contains { pattern in
                pattern.hasSuffix("*") ? media.hasPrefix(pattern.dropLast()) : media == pattern
            }
        } ?? fallback
    }
}

struct FileTypeTile: View {
    let name: String
    let mediaType: String

    var body: some View {
        let type = FileType.lookup(name: name, mediaType: mediaType)
        let color = Color(.sRGB, red: Double((type.color >> 16) & 255) / 255,
                          green: Double((type.color >> 8) & 255) / 255, blue: Double(type.color & 255) / 255)
        ImpoIcon(type.icon, size: 21)
            .foregroundStyle(.white)
            .frame(width: 42, height: 42)
            .background(color, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            .accessibilityHidden(true)
    }
}
