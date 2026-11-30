package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

/** Resolved chart data; invalid or missing values never become zero. */
@Serializable
data class GeneratedChart(val xAxis: List<String>? = null, val series: List<Series>) {
    @Serializable data class Point(val value: Double, val label: String? = null)
    @Serializable data class Series(val name: String? = null, val data: List<Point>)
    val count get() = series.firstOrNull()?.data?.size ?: 0
    fun label(index: Int) = xAxis?.get(index) ?: series.firstOrNull()?.data?.get(index)?.label ?: "${index + 1}"
    fun name(index: Int) = series[index].name?.takeIf { it.isNotEmpty() } ?: "Series ${index + 1}"
    companion object {
        private val decoder = Json { ignoreUnknownKeys = true }
        fun parse(type: String, json: String): GeneratedChart? = runCatching {
            require(type in listOf("line", "bar", "pie", "donut"))
            val chart = decoder.decodeFromString<GeneratedChart>(json)
            require(chart.series.size <= 8)
            require(chart.xAxis == null || (chart.xAxis.size == chart.count && chart.xAxis.all { it.length <= 120 }))
            val circular = type == "pie" || type == "donut"
            require(!circular || chart.series.size <= 1)
            chart.series.forEach { series ->
                require(series.data.size <= 64 && series.data.size == chart.count && (series.name?.length ?: 0) <= 120)
                series.data.forEach { point ->
                    require(point.value.isFinite() && abs(point.value) <= 1e12 && (!circular || point.value >= 0) && (point.label?.length ?: 0) <= 120)
                }
            }
            chart
        }.getOrNull()
    }
}
