package ai.impo.ui

import ai.impo.client.DeliveredFile
import ai.impo.client.ImagePreview
import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveredImageTest {
    @Test fun explicitTypesAndGenericFilenameFallback() {
        listOf(
            Triple("photo.bin", "IMAGE/JPEG; charset=binary", true),
            Triple("photo.HEIC", "application/octet-stream", true),
            Triple("photo.PNG", "", true),
            Triple("document.jpg", "application/pdf", false),
            Triple("document.pdf", "application/octet-stream", false),
        ).forEach { (name, type, expected) ->
            assertEquals(expected, isDeliveredImage(DeliveredFile("fixture", name, type, 1)))
        }
    }

    @Test fun aThumbnailLoadsThePreviewAndOnlyWithoutOneTheOriginal() {
        val original = DeliveredFile("upload_a", "Photo.jpg", "image/jpeg", 2_000_000)
        val withPreview = original.copy(preview = ImagePreview("upload_p", 640, 480))
        assertEquals(withPreview.previewFile, thumbnailSource(withPreview))
        assertEquals("upload_p", thumbnailSource(withPreview).fileId)
        assertEquals(original, thumbnailSource(original))
    }
}
