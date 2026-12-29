package ai.impo.photos

import ai.impo.client.PhotoLifeStatement
import com.photolife.intelligence.LifeGroup
import kotlinx.serialization.json.*

/** Local-only decisions for the film's reading view, year rows and bounded photo grids. */
object PhotoRecapPresentation {
    data class Tile(val id: String?, val more: Int = 0)
    data class Year(val year: Int, val group: LifeGroup, val ids: List<String>)
    enum class Field { Place, When, Shows, Food, Trip }
    data class Line(val field: Field, val value: String)
    data class Reading(val id: String, val lines: List<Line>)

    fun columns(fontScale: Float): Int = when {
        fontScale >= 1.6f -> 2
        fontScale >= 1.2f -> 3
        else -> 4
    }

    /** Reserve the last of eight tiles for the photos not shown. Count actual visible photos, not slots. */
    fun grid(ids: List<String>, total: Int, columns: Int = 4, maxRows: Int = 2): List<List<Tile>> {
        require(columns > 0 && maxRows > 0)
        val unique = ids.filter { it.isNotBlank() }.distinct()
        val count = maxOf(total, unique.size)
        val capacity = columns * maxRows
        val visible = unique.take(if (count > minOf(unique.size, capacity)) capacity - 1 else capacity)
        val tiles = visible.map { Tile(it) } + if (count > visible.size) listOf(Tile(null, count - visible.size)) else emptyList()
        return tiles.chunked(columns)
    }

    fun years(groups: List<LifeGroup>): List<Year> = groups.mapNotNull { group ->
        if (group.kind != LifeGroup.Kind.year) return@mapNotNull null
        val year = group.id.removePrefix("year:").toIntOrNull() ?: return@mapNotNull null
        Year(year, group, group.sampleAssetIDs.distinct().take(3))
    }.sortedByDescending { it.year }

    /** The caller supplies only IDs whose source and evidence hash still stand. Never substitute other photos. */
    fun statementThumbnails(ids: List<String>): List<String> = ids.filter { it.isNotBlank() }.distinct().take(2)

    fun statements(summary: PhotoLifeStatement?, fields: List<List<PhotoLifeStatement>>, expanded: Boolean): List<PhotoLifeStatement> =
        fields.flatten().ifEmpty { listOfNotNull(summary) }.let { if (expanded) it else it.take(5) }

    fun trips(groups: List<LifeGroup>): List<LifeGroup> = groups.filter { it.kind == LifeGroup.Kind.trip }
        .sortedWith(compareByDescending<LifeGroup> { it.lastDay ?: it.firstDay ?: "" }.thenBy { it.id })

    /** Only returned index fields. No OCR, coordinates, confidence values or guessed food/trip labels. */
    fun reading(result: JsonElement, id: String, groups: List<LifeGroup> = emptyList()): Reading? {
        val photo = ((result as? JsonObject)?.get("photos") as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstOrNull { it.string("asset_id") == id } ?: return null
        val location = photo["location"] as? JsonObject
        val place = (photo.strings("places") + listOfNotNull(location?.string("city"), location?.string("country"))).distinct()
        val food = photo["food"] as? JsonObject
        val sees = (photo["labels"] as? JsonArray)?.mapNotNull { value ->
            (value as? JsonObject)?.string("label") ?: (value as? JsonPrimitive)?.contentOrNull
        }.orEmpty().filter { it.isNotBlank() }.distinct().take(6)
        return Reading(id, buildList {
            if (place.isNotEmpty()) add(Line(Field.Place, place.joinToString(" · ")))
            photo.string("date")?.let { add(Line(Field.When, it)) }
            if (sees.isNotEmpty()) add(Line(Field.Shows, sees.joinToString(" · ")))
            val dishes = food?.strings("dishes").orEmpty().ifEmpty { food?.strings("cuisines").orEmpty() }
            if (dishes.isNotEmpty()) add(Line(Field.Food, dishes.distinct().take(4).joinToString(" · ")))
            trips(groups).firstOrNull { id in it.sampleAssetIDs }?.let { add(Line(Field.Trip, it.title)) }
        })
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    private fun JsonObject.strings(key: String): List<String> = (get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
}
