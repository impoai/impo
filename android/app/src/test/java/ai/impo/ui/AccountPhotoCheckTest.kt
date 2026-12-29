package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountPhotoCheckTest {
    private fun segment(marker: Int, payload: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload
    private val start = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val jfif = segment(0xE0, "JFIF\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(9))
    private val frame = segment(0xC0, byteArrayOf(8, 0x03, 0x00, 0x04, 0x00, 3) + ByteArray(9))
    private val scan = segment(0xDA, ByteArray(10))

    @Test fun readsTheSizeAndWhetherExifIsThere() {
        assertEquals(AccountPhotoCheck.Jpeg(1024, 768, exif = false), AccountPhotoCheck.inspect(start + jfif + frame + scan))
        val exif = segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(12))
        assertEquals(AccountPhotoCheck.Jpeg(1024, 768, exif = true), AccountPhotoCheck.inspect(start + exif + frame + scan))
        val xmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1))
        assertEquals(AccountPhotoCheck.Jpeg(1024, 768, exif = false), AccountPhotoCheck.inspect(start + xmp + frame + scan))
    }

    @Test fun anythingElseIsUnreadable() {
        assertNull(AccountPhotoCheck.inspect(ByteArray(0)))
        assertNull(AccountPhotoCheck.inspect("not a photo".toByteArray()))
        assertNull(AccountPhotoCheck.inspect(start + jfif + scan))
        assertNull(AccountPhotoCheck.inspect(start + jfif.copyOf(8)))
    }

    @Test fun theLogLineSaysWhereWhatSizeAndExif() {
        assertEquals("saved /cache/account-photo-check/crop.jpg 1024x1024 183402 bytes exif=no",
            AccountPhotoCheck.line("/cache/account-photo-check/crop.jpg", 183402, AccountPhotoCheck.Jpeg(1024, 1024, exif = false)))
        assertEquals("saved /c/crop.jpg unreadable 12 bytes exif=unknown", AccountPhotoCheck.line("/c/crop.jpg", 12, null))
    }
}
