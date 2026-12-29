package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.R
import ai.impo.TestAppCatalog
import ai.impo.appString
import ai.impo.ui.PhotoCrop.Pixels
import ai.impo.ui.PhotoCrop.Plan
import ai.impo.ui.PhotoCrop.Square
import ai.impo.ui.PhotoCrop.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import java.util.Locale

class PhotoCropTest {
    @get:Rule val translations: TestRule = TestAppCatalog()
    private val frame = 1000f
    private val landscape = Pixels(4000, 3000)
    private val portrait = Pixels(3000, 4000)

    @Test fun aLandscapePhotoStartsAsTheCentredSquareAndPansOnlySideways() {
        val fit = PhotoCrop.fit(landscape)
        assertEquals(View(1f, 2000f, 1500f), fit)
        assertEquals(Square(500, 0, 3000), PhotoCrop.square(landscape, fit))
        assertEquals(Square(0, 0, 3000), PhotoCrop.square(landscape, PhotoCrop.pan(landscape, fit, frame, 10_000f, 10_000f)))
        assertEquals(Square(1000, 0, 3000), PhotoCrop.square(landscape, PhotoCrop.pan(landscape, fit, frame, -10_000f, -10_000f)))
        assertEquals(Plan(1365, 1024, 171, 0, 1024, 1024), PhotoCrop.plan(landscape, Square(500, 0, 3000)))
    }

    @Test fun aPortraitPhotoStartsAsTheCentredSquare() {
        val fit = PhotoCrop.fit(portrait)
        assertEquals(Square(0, 500, 3000), PhotoCrop.square(portrait, fit))
        assertEquals(Plan(1024, 1365, 0, 171, 1024, 1024), PhotoCrop.plan(portrait, PhotoCrop.square(portrait, fit)))
    }

    @Test fun aSidewaysCameraPhotoIsCutInTheUprightPixelsTheDecoderReports() {
        val upright = Pixels(3024, 4032)
        val square = PhotoCrop.square(upright, PhotoCrop.fit(upright))
        assertEquals(Square(0, 504, 3024), square)
        assertEquals(Plan(1024, 1365, 0, 171, 1024, 1024), PhotoCrop.plan(upright, square))
    }

    @Test fun aPhotoSmallerThanTheOutputKeepsItsOwnSizeAndDoesNotZoom() {
        val small = Pixels(600, 800)
        assertEquals(1f, PhotoCrop.maxZoom(small))
        val fit = PhotoCrop.fit(small)
        assertEquals(fit, PhotoCrop.doubleTap(small, fit, frame, 0f, 0f))
        assertEquals(fit, PhotoCrop.zoomAt(small, fit, frame, 3f, 0f, 0f))
        assertEquals(Plan(600, 800, 0, 100, 600, 600), PhotoCrop.plan(small, PhotoCrop.square(small, fit)))
        assertEquals(500, PhotoCrop.plan(Pixels(500, 500), Square(0, 0, 500)).output)
    }

    @Test fun doubleTapTogglesBetweenFitAndTwiceAroundTheTap() {
        val fit = PhotoCrop.fit(landscape)
        val twice = PhotoCrop.doubleTap(landscape, fit, frame, 0f, 0f)
        assertEquals(2f, twice.zoom)
        assertEquals(Square(1250, 750, 1500), PhotoCrop.square(landscape, twice))
        val back = PhotoCrop.doubleTap(landscape, twice, frame, 0f, 0f)
        assertEquals(1f, back.zoom)
        assertEquals(Square(500, 0, 3000), PhotoCrop.square(landscape, back))
        val aside = PhotoCrop.doubleTap(landscape, fit, frame, 250f, 0f)
        assertEquals(Square(1625, 750, 1500), PhotoCrop.square(landscape, aside))
    }

    @Test fun zoomStopsAtFiveTimesOrTheOutputPixelsWhicheverComesFirst() {
        assertEquals(3000f / 1024f, PhotoCrop.maxZoom(landscape))
        val deepest = PhotoCrop.zoomAt(landscape, PhotoCrop.fit(landscape), frame, 10f, 0f, 0f)
        assertEquals(1024, PhotoCrop.square(landscape, deepest).side)
        val large = Pixels(8000, 6000)
        assertEquals(5f, PhotoCrop.maxZoom(large))
        assertEquals(1f, PhotoCrop.zoomAt(large, PhotoCrop.fit(large), frame, .2f, 0f, 0f).zoom)
    }

    @Test fun aLargePhotoDecodesWithinTheBudget() {
        val large = Pixels(8000, 6000)
        val fit = PhotoCrop.plan(large, PhotoCrop.square(large, PhotoCrop.fit(large)))
        assertEquals(1024, fit.output)
        val deepest = PhotoCrop.zoomAt(large, PhotoCrop.fit(large), frame, 5f, 0f, 0f)
        val plan = PhotoCrop.plan(large, PhotoCrop.square(large, deepest))
        assertEquals(Plan(4000, 3000, 1700, 1200, 600, 600), plan)
        assertTrue(plan.width.toLong() * plan.height <= PhotoCrop.DECODE_BUDGET)
    }

    @Test fun thePhotoAlwaysCoversTheFrame() {
        for (size in listOf(landscape, portrait, Pixels(600, 800), Pixels(12_000, 3000))) {
            var view = PhotoCrop.fit(size)
            for ((factor, move) in listOf(1.7f to 400f, 3f to -900f, .5f to 2500f, 9f to -5000f, .1f to 77f)) {
                view = PhotoCrop.pan(size, PhotoCrop.zoomAt(size, view, frame, factor, move, -move), frame, move, move / 2)
                val square = PhotoCrop.square(size, view)
                assertTrue(view.zoom in 1f..PhotoCrop.maxZoom(size))
                assertTrue(square.left >= 0 && square.top >= 0 && square.side >= 1)
                assertTrue(square.left + square.side <= size.width && square.top + square.side <= size.height)
            }
        }
    }

    @Test fun theZoomActionsStepByAQuarterAroundTheCentreLikeIos() {
        val fit = PhotoCrop.fit(landscape)
        val closer = PhotoCrop.step(landscape, fit, PhotoCrop.ZOOM_STEP)
        assertEquals(View(1.25f, 2000f, 1500f), closer)
        assertEquals(fit, PhotoCrop.step(landscape, closer, -PhotoCrop.ZOOM_STEP))
        assertEquals(fit, PhotoCrop.step(landscape, fit, -PhotoCrop.ZOOM_STEP))
        assertEquals(PhotoCrop.maxZoom(landscape), PhotoCrop.step(landscape, View(2.9f, 2000f, 1500f), PhotoCrop.ZOOM_STEP).zoom)
    }

    @Test fun theLabelsMatchIosAndWeb() {
        assertEquals("Crop photo", appString(R.string.photo_crop_title))
        assertEquals("Photo crop frame", appString(R.string.photo_crop_frame))
        assertEquals("Zoom 150%", photoCropZoomState(1.5f))
        assertEquals("Zoom 100%", photoCropZoomState(1f))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals(listOf("裁剪照片", "照片裁剪框", "缩放 125%"),
            listOf(appString(R.string.photo_crop_title), appString(R.string.photo_crop_frame), photoCropZoomState(1.25f)))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals(listOf("裁切照片", "照片裁切框", "縮放 200%"),
            listOf(appString(R.string.photo_crop_title), appString(R.string.photo_crop_frame), photoCropZoomState(2f)))
    }

    @Test fun theShownCopyIsBounded() {
        assertEquals(Pixels(2731, 2048), PhotoCrop.displaySize(landscape))
        assertEquals(Pixels(4096, 1024), PhotoCrop.displaySize(Pixels(12_000, 3000)))
        assertEquals(Pixels(600, 800), PhotoCrop.displaySize(Pixels(600, 800)))
    }
}
