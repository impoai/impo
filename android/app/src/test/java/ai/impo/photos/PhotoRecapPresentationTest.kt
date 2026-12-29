package ai.impo.photos

import ai.impo.client.PhotoLifeStatement
import com.photolife.intelligence.LifeGroup
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PhotoRecapPresentationTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun group(id: String, kind: LifeGroup.Kind = LifeGroup.Kind.year, date: String? = null) =
        LifeGroup(id, kind, id, 20, 4, lastDay = date, facts = emptyMap(), sampleAssetIDs = listOf("a", "a", "b", "c", "d"), membersFingerprint = "f")

    @Test fun gridFitsWithoutOverflowAtCapacity() {
        val rows = PhotoRecapPresentation.grid((1..8).map(Int::toString), 8)
        assertEquals(listOf(4, 4), rows.map { it.size })
        assertTrue(rows.flatten().all { it.more == 0 })
    }
    @Test fun overflowCountsTheReplacedTileAndUnloadedPhotos() {
        val tiles = PhotoRecapPresentation.grid((1..24).map(Int::toString), 100).flatten()
        assertEquals(8, tiles.size)
        assertEquals(93, tiles.last().more)
        assertNull(tiles.last().id)
        assertEquals(7, tiles.count { it.id != null })
    }
    @Test fun largerTextUsesFewerColumnsWithoutAddingRowsOrLosingTheOverflowCount() {
        assertEquals(listOf(4, 3, 2), listOf(1f, 1.3f, 2f).map(PhotoRecapPresentation::columns))
        val rows = PhotoRecapPresentation.grid((1..20).map(Int::toString), 100, columns = PhotoRecapPresentation.columns(2f))
        assertEquals(listOf(2, 2), rows.map { it.size })
        assertEquals(97, rows.last().last().more)
    }
    @Test fun sparseSamplesStillExposeAllRemainingPhotos() {
        val tiles = PhotoRecapPresentation.grid(listOf("a", "a", "", "b"), 20).flatten()
        assertEquals(listOf("a", "b", null), tiles.map { it.id })
        assertEquals(18, tiles.last().more)
        assertTrue(PhotoRecapPresentation.grid(emptyList(), 0).isEmpty())
    }
    @Test fun yearRowsUseOnlyRealYearsNewestFirstWithThreeDistinctPhotos() {
        val rows = PhotoRecapPresentation.years(listOf(group("year:2022"), group("year:2026"), group("year:unknown"), group("city:2025", LifeGroup.Kind.city)))
        assertEquals(listOf(2026, 2022), rows.map { it.year })
        assertEquals(listOf("a", "b", "c"), rows.first().ids)
    }
    @Test fun tripsUseDatesRatherThanSummaryOrder() {
        val trips = PhotoRecapPresentation.trips(listOf(group("trip:a", LifeGroup.Kind.trip, "2024-05-01"), group("trip:b", LifeGroup.Kind.trip, "2026-01-01"), group("year:2025")))
        assertEquals(listOf("trip:b", "trip:a"), trips.map { it.id })
    }
    @Test fun statementPhotosStayWithinSuppliedEvidence() {
        assertEquals(listOf("a", "b"), PhotoRecapPresentation.statementThumbnails(listOf("a", "a", "", "b", "c", "d")))
        assertTrue(PhotoRecapPresentation.statementThumbnails(emptyList()).isEmpty())
    }
    @Test fun profileShowsFirstFiveFieldsAndUsesSummaryOnlyAsFallback() {
        val lines = (1..8).map { PhotoLifeStatement("Line $it", emptyList()) }
        assertEquals(lines.drop(1).take(5), PhotoRecapPresentation.statements(lines[0], listOf(lines.drop(1)), false))
        assertEquals(lines.drop(1), PhotoRecapPresentation.statements(lines[0], listOf(lines.drop(1)), true))
        assertEquals(listOf(lines[0]), PhotoRecapPresentation.statements(lines[0], emptyList(), false))
    }
    @Test fun readingUsesOnlyIndexedFieldsOfTheExactPhoto() {
        val result = Json.parseToJsonElement("""{"photos":[{"asset_id":"a","date":"2026-03-14 20:12","places":["Ramen shop"],"location":{"city":"Tokyo","country":"JP","neighborhood":"Shinjuku"},"labels":[{"label":"noodles","probability":0.95}],"food":{"dishes":["ramen"],"ingredients":["egg"]},"text":"private OCR"}]}""")
        assertEquals(listOf(PhotoRecapPresentation.Field.Place, PhotoRecapPresentation.Field.When, PhotoRecapPresentation.Field.Shows, PhotoRecapPresentation.Field.Food), PhotoRecapPresentation.reading(result, "a")!!.lines.map { it.field })
        assertEquals("Ramen shop · Tokyo · JP", PhotoRecapPresentation.reading(result, "a")!!.lines.first().value)
        assertFalse(PhotoRecapPresentation.reading(result, "a").toString().contains("private OCR"))
        assertNull(PhotoRecapPresentation.reading(result, "other"))
    }
    @Test fun readingNamesOnlyAKnownTripThatContainsThisPhoto() {
        val result = Json.parseToJsonElement("""{"photos":[{"asset_id":"a"}]}""")
        val trip = group("trip:tokyo", LifeGroup.Kind.trip, "2026-03-14")
        assertEquals(PhotoRecapPresentation.Field.Trip, PhotoRecapPresentation.reading(result, "a", listOf(trip))!!.lines.single().field)
        assertTrue(PhotoRecapPresentation.reading(result, "a", listOf(trip.copy(sampleAssetIDs = listOf("other"))))!!.lines.isEmpty())
    }
    @Test fun missingReadingFieldsStayAbsent() {
        val result = Json.parseToJsonElement("""{"photos":[{"asset_id":"a","date":"","places":[],"labels":[],"food":{"dishes":[]}}]}""")
        assertTrue(PhotoRecapPresentation.reading(result, "a")!!.lines.isEmpty())
        assertNull(PhotoRecapPresentation.reading(Json.parseToJsonElement("{}"), "a"))
    }
}
