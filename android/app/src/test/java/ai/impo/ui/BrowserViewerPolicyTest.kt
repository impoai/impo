package ai.impo.ui

import org.junit.Assert.*
import org.junit.Test

class BrowserViewerPolicyTest {
    @Test fun liveViewLoadsOnlyHttpsBrowserbasePagesWithoutCredentials() {
        assertTrue(BrowserViewerPolicy.allowsNavigation("https://www.browserbase.com/devtools-fullscreen/inspector.html?wss=connect.browserbase.com"))
        assertTrue(BrowserViewerPolicy.allowsNavigation("https://browserbase.com/"))
        assertTrue(BrowserViewerPolicy.allowsNavigation("HTTPS://Connect.BrowserBase.com/x"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("http://www.browserbase.com/"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("https://browserbase.com.example.com/"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("https://evilbrowserbase.com/"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("https://user:secret@www.browserbase.com/"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("file:///data/data/ai.impo.android/files/x"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("javascript:alert(1)"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("intent://browserbase.com#Intent;end"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("http://127.0.0.1:3011/fixture/browser-view"))
        assertFalse(BrowserViewerPolicy.allowsNavigation("not a url"))
    }
    @Test fun addressAcceptsBareDomainsLikeIos() {
        assertEquals("https://example.com", BrowserViewerPolicy.websiteAddress(" example.com "))
        assertEquals("http://example.com/a", BrowserViewerPolicy.websiteAddress("http://example.com/a"))
    }
    @Test fun bridgeAcceptsOnlyStringLocationOrDisconnectMessages() {
        assertEquals(BrowserViewerPolicy.BridgeMessage("https://example.com/", false), BrowserViewerPolicy.bridgeMessage("""{"url":"https://example.com/"}"""))
        assertEquals(BrowserViewerPolicy.BridgeMessage(null, true), BrowserViewerPolicy.bridgeMessage("""{"state":"disconnected"}"""))
        assertNull(BrowserViewerPolicy.bridgeMessage("""{"url":42}"""))
        assertNull(BrowserViewerPolicy.bridgeMessage("""{"state":"connected"}"""))
        assertNull(BrowserViewerPolicy.bridgeMessage("[]"))
        assertNull(BrowserViewerPolicy.bridgeMessage("not json"))
        assertNull(BrowserViewerPolicy.bridgeMessage(null))
    }
}
