import Foundation

func validPackAsset(_ path: String, _ data: Data) -> Bool {
    let bytes = [UInt8](data)
    func n(_ offset: Int, _ count: Int, little: Bool = false) -> Int {
        guard offset >= 0, count <= bytes.count - offset else { return -1 }
        var value = 0
        for step in 0..<count {
            value = value * 256 + Int(bytes[little ? offset + count - 1 - step : offset + step])
        }
        return value
    }
    func text(_ offset: Int, _ count: Int) -> String {
        guard offset >= 0, count <= bytes.count - offset else { return "" }
        return String(bytes: bytes[offset..<(offset + count)], encoding: .ascii) ?? ""
    }
    func dimensions(_ w: Int, _ h: Int) -> Bool { w > 0 && h > 0 && w <= 8192 && h <= 8192 && w * h <= 16777216 }
    switch path.split(separator: ".").last {
    case "png":
        guard bytes.count >= 45, Array(bytes.prefix(8)) == [137,80,78,71,13,10,26,10], n(8, 4) == 13,
              text(12, 4) == "IHDR", dimensions(n(16, 4), n(20, 4)) else { return false }
        var offset = 8, image = false
        while offset + 12 <= bytes.count {
            let size = n(offset, 4), kind = text(offset + 4, 4)
            guard size <= bytes.count - offset - 12 else { return false }
            image = image || kind == "IDAT"
            offset += size + 12
            if kind == "IEND" { return image && size == 0 && offset == bytes.count }
        }
        return false
    case "jpg", "jpeg":
        guard bytes.count >= 4, n(0, 2) == 0xffd8, n(bytes.count - 2, 2) == 0xffd9 else { return false }
        var offset = 2, sized = false
        while offset + 4 < bytes.count {
            guard n(offset, 1) == 255 else { return false }
            offset += 1
            while n(offset, 1) == 255 { offset += 1 }
            let kind = n(offset, 1)
            offset += 1
            if kind == 218 || kind == 217 { break }
            let size = n(offset, 2)
            guard size >= 2, size <= bytes.count - offset else { return false }
            if [192,193,194,195,197,198,199,201,202,203,205,206,207].contains(kind) {
                guard size >= 8, dimensions(n(offset + 5, 2), n(offset + 3, 2)) else { return false }
                sized = true
            }
            offset += size
        }
        return sized
    case "webp":
        guard bytes.count >= 30, text(0, 4) == "RIFF", text(8, 4) == "WEBP", n(4, 4, little: true) + 8 == bytes.count else { return false }
        let size = n(16, 4, little: true), kind = text(12, 4)
        guard size <= bytes.count - 20 else { return false }
        if kind == "VP8X" { return dimensions(1 + n(24, 3, little: true), 1 + n(27, 3, little: true)) }
        if kind == "VP8L" {
            let bits = n(21, 4, little: true)
            return size >= 5 && n(20, 1) == 47 && dimensions((bits & 16383) + 1, ((bits >> 14) & 16383) + 1)
        }
        return kind == "VP8 " && size >= 10 && n(23, 3) == 0x9d012a && dimensions(n(26, 2, little: true) & 16383, n(28, 2, little: true) & 16383)
    case "wav":
        guard bytes.count >= 44, text(0, 4) == "RIFF", text(8, 4) == "WAVE", n(4, 4, little: true) + 8 == bytes.count else { return false }
        var offset = 12, format = false, audio = false
        while offset + 8 <= bytes.count {
            let size = n(offset + 4, 4, little: true), kind = text(offset, 4)
            guard size <= bytes.count - offset - 8 else { return false }
            if kind == "fmt " {
                guard size >= 16, [1, 3].contains(n(offset + 8, 2, little: true)), [1, 2].contains(n(offset + 10, 2, little: true)),
                      (8000...192000).contains(n(offset + 12, 4, little: true)) else { return false }
                format = true
            }
            audio = audio || (kind == "data" && size > 0)
            offset += 8 + size + (size & 1)
        }
        return format && audio && offset == bytes.count
    case "mp3":
        var offset = 0
        if text(0, 3) == "ID3" {
            guard bytes.count >= 10, bytes[6..<10].allSatisfy({ $0 < 128 }) else { return false }
            offset = 10 + bytes[6..<10].reduce(0) { $0 * 128 + Int($1) }
        }
        return offset + 4 <= bytes.count && n(offset, 1) == 255 && (n(offset + 1, 1) & 224) == 224 && (n(offset + 1, 1) & 6) != 0 &&
            (n(offset + 2, 1) & 240) != 240 && (n(offset + 2, 1) & 240) != 0 && (n(offset + 2, 1) & 12) != 12
    case "bin":
        guard text(0, 4) == "glTF" else { return true }
        guard bytes.count >= 20, n(4, 4, little: true) == 2, n(8, 4, little: true) == bytes.count else { return false }
        var offset = 12, count = 0
        while offset + 8 <= bytes.count {
            let size = n(offset, 4, little: true), kind = n(offset + 4, 4, little: true)
            guard size % 4 == 0, size <= bytes.count - offset - 8 else { return false }
            if count == 0 {
                guard kind == 0x4e4f534a,
                      (try? JSONSerialization.jsonObject(with: Data(bytes[(offset + 8)..<(offset + 8 + size)]), options: [.fragmentsAllowed])) != nil else { return false }
            }
            count += 1
            offset += 8 + size
        }
        return count > 0 && offset == bytes.count
    default: return false
    }
}
