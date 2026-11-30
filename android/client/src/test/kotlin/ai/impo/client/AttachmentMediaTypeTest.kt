package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentMediaTypeTest {
    @Test fun anyTypeIsKeptAndAMissingOneIsOctetStream() {
        assertEquals("text/html", attachmentMediaType("text/html"))
        assertEquals("application/zip", attachmentMediaType("Application/ZIP"))
        assertEquals("application/octet-stream", attachmentMediaType(null))
        assertEquals("application/octet-stream", attachmentMediaType("*/*"))
        assertEquals("application/octet-stream", attachmentMediaType("text/html; charset=utf-8"))
    }
}
