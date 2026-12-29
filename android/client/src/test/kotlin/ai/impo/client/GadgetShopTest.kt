package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GadgetShopTest {
    private fun decode(json: String) = GadgetShopCatalog.decode(json) ?: error("not a good copy: $json")

    @Test fun catalogDecodesProductsAndIgnoresUnknownFields() {
        val catalog = decode("""
            {"version":1,"note":"later","products":[{"id":"tennis-dog","languages":["zh"],"name":"网球小狗","summary":"AI 智能机器狗",
            "price":"¥369 起","seller":"乐丫丫数智科技","image":"https://impo.ai/gadgets/shop/v1/tennis-dog.jpg",
            "url":"https://impo.ai/gadgets/shop/v1/tennis-dog/","badge":"new"}]}
        """)
        assertEquals(1, catalog.version)
        assertEquals(listOf(GadgetShopProduct("tennis-dog", listOf("zh"), "网球小狗", "AI 智能机器狗", "¥369 起", "乐丫丫数智科技",
            "https://impo.ai/gadgets/shop/v1/tennis-dog.jpg", "https://impo.ai/gadgets/shop/v1/tennis-dog/")), catalog.products)
    }

    @Test fun productsWithoutNamePictureOrHttpsLinkAreSkipped() {
        val catalog = decode("""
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
        """)
        assertEquals(listOf("kept", "No id"), catalog.products.map { it.id })
        assertEquals("https://m.tb.cn/h.example", catalog.products.first().url)
        assertEquals("", catalog.products.first().summary)
    }

    @Test fun aCatalogWithoutProductsOrVersionIsNotAGoodCopy() {
        assertNull(GadgetShopCatalog.decode("""{"version":1}"""))
        assertNull(GadgetShopCatalog.decode("""{"products":[]}"""))
        assertNull(GadgetShopCatalog.decode("""{"version":1,"products":{}}"""))
        assertNull(GadgetShopCatalog.decode("""{"version":"1","products":[]}"""))
        assertNull(GadgetShopCatalog.decode("not json"))
        assertEquals(emptyList<GadgetShopProduct>(), decode("""{"version":1,"products":[]}""").products)
    }

    @Test fun productsFollowTheInterfaceLanguagePrefix() {
        val catalog = decode("""
            {"version":1,"products":[
              {"id":"zh","languages":["zh"],"name":"A","image":"https://impo.ai/a.jpg","url":"https://shop.example/a"},
              {"id":"tw","languages":["zh-TW"],"name":"B","image":"https://impo.ai/b.jpg","url":"https://shop.example/b"},
              {"id":"none","name":"C","image":"https://impo.ai/c.jpg","url":"https://shop.example/c"}
            ]}
        """)
        assertEquals(listOf("zh"), catalog.products("zh-CN").map { it.id })
        assertEquals(listOf("zh", "tw"), catalog.products("zh-TW").map { it.id })
        assertEquals(listOf("zh"), catalog.products("zh_Hant_TW").map { it.id })
        assertEquals(emptyList<GadgetShopProduct>(), catalog.products("en-US"))
        assertEquals(emptyList<GadgetShopProduct>(), catalog.products("zhx"))
    }

    @Test fun keptImageNamesAreStableAndKeepTheExtension() {
        val code = "https://impo.ai/gadgets/shop/v1/tennis-dog-code.png"
        assertEquals(GadgetShopCatalog.keptName(code), GadgetShopCatalog.keptName(code))
        assertTrue(GadgetShopCatalog.keptName(code).endsWith(".png"))
        assertEquals(36, GadgetShopCatalog.keptName(code).length)
        assertNotEquals(GadgetShopCatalog.keptName(code), GadgetShopCatalog.keptName("https://impo.ai/gadgets/shop/v1/tennis-dog.png"))
        assertEquals(32, GadgetShopCatalog.keptName("https://impo.ai/code").length)
        assertEquals(32, GadgetShopCatalog.keptName("https://impo.ai/gadgets/shop/v1/tennis-dog/").length)
    }
}
