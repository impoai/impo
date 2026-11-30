package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerThumbnailTest {
    @Test fun composerImagesFollowTheSentImageRule() {
        listOf(
            Triple("Photo 2026-11-27 10.00.00.jpg", "image/jpeg", true),
            Triple("scan.HEIC", "application/octet-stream", true),
            Triple("screenshot.png", "", true),
            Triple("report.pdf", "application/pdf", false),
            Triple("clip.mp4", "video/mp4", false),
            Triple("notes.txt", "application/octet-stream", false),
        ).forEach { (name, type, expected) -> assertEquals(name, expected, isComposerImage(name, type)) }
    }

    @Test fun thumbnailCoversTheTileAtScreenDensityWithoutUpscaling() {
        assertEquals(256 to 192, composerThumbnailSize(4032, 3024, 3f))
        assertEquals(192 to 256, composerThumbnailSize(3024, 4032, 4f))
        assertEquals(128 to 128, composerThumbnailSize(1000, 1000, 2f))
        assertEquals(224 to 168, composerThumbnailSize(4032, 3024, 2.625f))
        assertEquals(85 to 64, composerThumbnailSize(4032, 3024, 0.5f))
        assertEquals(100 to 80, composerThumbnailSize(100, 80, 3f))
        assertEquals(1536 to 128, composerThumbnailSize(12000, 1000, 3f))
    }

    @Test fun entriesKeepTheOrderTheyWereAdded() {
        assertEquals(listOf("a", "b", "c"), composerOrder(listOf("b", "a", "c"), listOf("a", "b", "c")) { it })
        assertEquals(listOf("x", "y", "a", "b"), composerOrder(listOf("x", "b", "y", "a"), listOf("a", "b")) { it })
    }
}
