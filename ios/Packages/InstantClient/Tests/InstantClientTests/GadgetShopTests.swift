import XCTest
@testable import InstantClient

final class GadgetShopTests: XCTestCase {
    private func decode(_ json: String) throws -> GadgetShopCatalog {
        try JSONDecoder().decode(GadgetShopCatalog.self, from: Data(json.utf8))
    }

    func testCatalogDecodesProductsAndIgnoresUnknownFields() throws {
        let catalog = try decode(#"""
        {"version":1,"note":"later","products":[{"id":"tennis-dog","languages":["zh"],"name":"网球小狗","summary":"AI 智能机器狗",
        "price":"¥369 起","seller":"乐丫丫数智科技","image":"https://impo.ai/gadgets/shop/v1/tennis-dog.jpg",
        "url":"https://impo.ai/gadgets/shop/v1/tennis-dog/","badge":"new"}]}
        """#)
        XCTAssertEqual(catalog.version, 1)
        XCTAssertEqual(catalog.products, [GadgetShopCatalog.Product(
            id: "tennis-dog", languages: ["zh"], name: "网球小狗", summary: "AI 智能机器狗", price: "¥369 起", seller: "乐丫丫数智科技",
            image: URL(string: "https://impo.ai/gadgets/shop/v1/tennis-dog.jpg")!,
            url: URL(string: "https://impo.ai/gadgets/shop/v1/tennis-dog/")!)])
    }

    func testProductsWithoutNamePictureOrHttpsLinkAreSkipped() throws {
        let catalog = try decode(#"""
        {"version":1,"products":[
          {"id":"no-name","languages":["zh"],"image":"https://impo.ai/a.jpg","url":"https://shop.example/a"},
          {"id":"blank-name","languages":["zh"],"name":"  ","image":"https://impo.ai/a.jpg","url":"https://shop.example/a"},
          {"id":"no-image","languages":["zh"],"name":"A","url":"https://shop.example/a"},
          {"id":"no-link","languages":["zh"],"name":"B","image":"https://impo.ai/b.jpg"},
          {"id":"null-link","languages":["zh"],"name":"B","image":"https://impo.ai/b.jpg","url":null},
          {"id":"plain-http","languages":["zh"],"name":"C","image":"http://impo.ai/c.jpg","url":"https://shop.example/c"},
          {"id":"http-link","languages":["zh"],"name":"C","image":"https://impo.ai/c.jpg","url":"http://shop.example/c"},
          {"id":"app-link","languages":["zh"],"name":"C","image":"https://impo.ai/c.jpg","url":"weixin://dl/business/?t=abc"},
          {"id":"script","languages":["zh"],"name":"C","image":"https://impo.ai/c.jpg","url":"javascript:alert(1)"},
          {"id":"wrong-type","languages":["zh"],"name":7,"image":"https://impo.ai/d.jpg","url":"https://shop.example/d"},
          "not a product",
          {"id":"kept","languages":["zh"],"name":"E","image":"https://impo.ai/e.jpg","url":"https://m.tb.cn/h.example"},
          {"id":"kept","languages":["zh"],"name":"Duplicate","image":"https://impo.ai/f.jpg","url":"https://shop.example/f"},
          {"languages":["zh"],"name":"No id","image":"https://impo.ai/g.jpg","url":"https://shop.example/g"}
        ]}
        """#)
        XCTAssertEqual(catalog.products.map(\.id), ["kept", "No id"])
        XCTAssertEqual(catalog.products.first?.url.absoluteString, "https://m.tb.cn/h.example")
        XCTAssertEqual(catalog.products.first?.summary, "")
    }

    func testACatalogWithoutProductsOrVersionIsNotAGoodCopy() {
        XCTAssertThrowsError(try decode(#"{"version":1}"#))
        XCTAssertThrowsError(try decode(#"{"products":[]}"#))
        XCTAssertThrowsError(try decode(#"{"version":1,"products":{}}"#))
        XCTAssertEqual(try decode(#"{"version":1,"products":[]}"#).products, [])
    }

    func testProductsFollowTheInterfaceLanguagePrefix() throws {
        let catalog = try decode(#"""
        {"version":1,"products":[
          {"id":"zh","languages":["zh"],"name":"A","image":"https://impo.ai/a.jpg","url":"https://shop.example/a"},
          {"id":"tw","languages":["zh-TW"],"name":"B","image":"https://impo.ai/b.jpg","url":"https://shop.example/b"},
          {"id":"none","name":"C","image":"https://impo.ai/c.jpg","url":"https://shop.example/c"}
        ]}
        """#)
        XCTAssertEqual(catalog.products(for: "zh-CN").map(\.id), ["zh"])
        XCTAssertEqual(catalog.products(for: "zh-TW").map(\.id), ["zh", "tw"])
        XCTAssertEqual(catalog.products(for: "zh_Hant_TW").map(\.id), ["zh"])
        XCTAssertEqual(catalog.products(for: "en-US"), [])
        XCTAssertEqual(catalog.products(for: "zhx"), [])
    }

    func testKeptImageNamesAreStableAndKeepTheExtension() {
        let code = URL(string: "https://impo.ai/gadgets/shop/v1/tennis-dog-code.png")!
        XCTAssertEqual(GadgetShopCatalog.keptName(for: code), GadgetShopCatalog.keptName(for: code))
        XCTAssertTrue(GadgetShopCatalog.keptName(for: code).hasSuffix(".png"))
        XCTAssertEqual(GadgetShopCatalog.keptName(for: code).count, 36)
        XCTAssertNotEqual(GadgetShopCatalog.keptName(for: code), GadgetShopCatalog.keptName(for: URL(string: "https://impo.ai/gadgets/shop/v1/tennis-dog.png")!))
        XCTAssertEqual(GadgetShopCatalog.keptName(for: URL(string: "https://impo.ai/code")!).count, 32)
    }
}
