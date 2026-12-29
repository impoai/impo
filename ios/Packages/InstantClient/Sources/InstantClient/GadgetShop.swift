import Foundation
import CryptoKit

public struct GadgetShopCatalog: Decodable, Equatable, Sendable {
    public static let address = URL(string: "https://impo.ai/gadgets/shop/v1.json")!

    public struct Product: Equatable, Hashable, Sendable, Identifiable {
        public let id: String
        public let languages: [String]
        public let name: String
        public let summary: String
        public let price: String
        public let seller: String
        public let image: URL
        public let url: URL
        public let openlink: URL?

        public init(id: String, languages: [String], name: String, summary: String, price: String, seller: String,
                    image: URL, url: URL, openlink: URL? = nil) {
            self.id = id; self.languages = languages; self.name = name; self.summary = summary; self.price = price
            self.seller = seller; self.image = image; self.url = url; self.openlink = openlink
        }

        public func shows(in language: String) -> Bool {
            let tag = GadgetShopCatalog.tag(language)
            return languages.contains { prefix in
                let prefix = GadgetShopCatalog.tag(prefix)
                return !prefix.isEmpty && (tag == prefix || tag.hasPrefix(prefix + "-"))
            }
        }
    }

    public let version: Int
    public let products: [Product]

    public init(version: Int, products: [Product]) {
        self.version = version
        self.products = products
    }

    public func products(for language: String) -> [Product] {
        products.filter { $0.shows(in: language) }
    }

    private enum CodingKeys: String, CodingKey { case version, products }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        version = try container.decode(Int.self, forKey: .version)
        var seen = Set<String>()
        products = try container.decode([Entry].self, forKey: .products).compactMap(\.product).filter { seen.insert($0.id).inserted }
    }

    private struct Entry: Decodable {
        let product: Product?

        private enum Keys: String, CodingKey { case id, languages, name, summary, price, seller, image, url, openlink }

        init(from decoder: any Decoder) throws {
            guard let fields = try? decoder.container(keyedBy: Keys.self) else { product = nil; return }
            func text(_ key: Keys) -> String {
                (try? fields.decodeIfPresent(String.self, forKey: key))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            }
            func address(_ key: Keys) -> URL? {
                guard let url = URL(string: text(key)), url.scheme?.lowercased() == "https", url.host() != nil else { return nil }
                return url
            }
            let name = text(.name)
            guard !name.isEmpty, let image = address(.image), let url = address(.url) else { product = nil; return }
            let id = text(.id)
            let languages = (try? fields.decodeIfPresent([String].self, forKey: .languages)) ?? []
            product = Product(id: id.isEmpty ? name : id, languages: languages, name: name, summary: text(.summary),
                              price: text(.price), seller: text(.seller), image: image, url: url,
                              openlink: address(.openlink).flatMap { $0.host() == "impo.ai" ? $0 : nil })
        }
    }

    static func tag(_ language: String) -> String {
        language.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "_", with: "-").lowercased()
    }

    public static func keptName(for url: URL) -> String {
        let hash = SHA256.hash(data: Data(url.absoluteString.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
        let ext = url.pathExtension.lowercased()
        return !ext.isEmpty && ext.count <= 5 && ext.allSatisfy({ $0.isLetter || $0.isNumber }) ? hash + "." + ext : hash
    }

    public static func fetch() async throws -> (catalog: GadgetShopCatalog, data: Data) {
        var request = URLRequest(url: address)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await URLSession.shared.impoData(for: request, template: "/gadgets/shop")
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return (try JSONDecoder().decode(GadgetShopCatalog.self, from: data), data)
    }

    /// A fresh WeChat link for one tap. It expires, so it is never kept.
    public static func fetchOpenlink(_ address: URL) async throws -> URL {
        var request = URLRequest(url: address, timeoutInterval: 6)
        request.httpMethod = "POST"
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await URLSession.shared.impoData(for: request, template: "/gadgets/shop/open")
        guard (response as? HTTPURLResponse)?.statusCode == 200, let link = openlink(from: data) else { throw URLError(.badServerResponse) }
        return link
    }

    static func openlink(from data: Data) -> URL? {
        struct Answer: Decodable { let openlink: String }
        guard let text = try? JSONDecoder().decode(Answer.self, from: data).openlink,
              text.hasPrefix("weixin://dl/business/?") else { return nil }
        return URL(string: text)
    }

    public static func fetchImage(_ url: URL) async throws -> Data {
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await URLSession.shared.impoData(for: request, template: "/gadgets/shop/image")
        guard (response as? HTTPURLResponse)?.statusCode == 200, !data.isEmpty else { throw URLError(.badServerResponse) }
        return data
    }
}
