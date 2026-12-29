package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GallerySaveTest {
    @Test fun photosKeepTheirFileAndOtherImagesBecomePng() {
        assertEquals(GallerySave("IMG_1.jpg", "image/jpeg", decode = false, video = false), gallerySave("IMG_1.jpg", "image/jpeg"))
        assertEquals(GallerySave("scan.heic", "image/heic", decode = false, video = false), gallerySave("scan.heic", "IMAGE/HEIC; q=1"))
        assertEquals(GallerySave("chart.png", "image/png", decode = true, video = false), gallerySave("chart.svg", "image/svg+xml"))
        assertEquals(GallerySave("chart.png", "image/png", decode = true, video = false), gallerySave("chart.svg", ""))
        assertEquals(GallerySave("photo.webp", "image/webp", decode = false, video = false), gallerySave("photo.webp", "application/octet-stream"))
    }

    @Test fun videosGoToTheVideoCollection() {
        assertEquals(GallerySave("clip.mp4", "video/mp4", decode = false, video = true), gallerySave("clip.mp4", "video/mp4"))
        assertEquals(GallerySave("clip.mov", "video/quicktime", decode = false, video = true), gallerySave("clip.mov", ""))
    }
}
