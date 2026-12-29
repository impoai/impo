package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ai.impo.client.GeneratedChart
import com.amap.agenui.render.component.A2UIComponent
import com.github.mikephil.charting.charts.*
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.*
import com.github.mikephil.charting.formatter.ValueFormatter
import com.github.mikephil.charting.highlight.Highlight
import com.github.mikephil.charting.listener.OnChartValueSelectedListener
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.NumberFormat
import kotlin.math.roundToInt

/** Native MPAndroidChart engine used by AGenUI's example, with host-owned paint. */
class GeneratedChartComponent(id: String) : A2UIComponent(id, "Chart"), OnChartValueSelectedListener {
    private var host: LinearLayout? = null
    private var detail: TextView? = null
    private var model: GeneratedChart? = null
    private var kind = "line"
    private var selected: Pair<Int, Int>? = null
    private val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 10 }

    override fun onCreateView(context: Context): View {
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        host = content
        val viewport = object : ScrollView(context) {
            override fun dispatchDraw(canvas: Canvas) {
                // The SDK defaults generated views to visible overflow. This
                // adapter owns a scroll viewport, so its content must be clipped.
                val saved = canvas.save()
                canvas.clipRect(0, 0, width, height)
                super.dispatchDraw(canvas)
                canvas.restoreToCount(saved)
            }
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                // Contain tiny authored charts rather than drawing outside the
                // frame Yoga reserved for them.
                val density = resources.displayMetrics.density
                val height = maxOf(h, (160 * density).toInt())
                content.layoutParams = content.layoutParams.apply { this.height = height }
                // The inspection line keeps room for both of its lines at the user's font size,
                // as on iOS; a fixed reservation clipped it with large text.
                val footer = detail?.let { it.lineHeight * it.maxLines + (8 * density).toInt() } ?: (48 * density).toInt()
                (content.getChildAt(0) as? Chart<*>)?.let { chart ->
                    chart.layoutParams = LinearLayout.LayoutParams(-1, height - footer)
                }
                (content.getChildAt(0) as? BarLineChartBase<*>)?.let { chart ->
                    val count = (((height - footer) / density - 64) / 24).toInt().coerceIn(2, 5)
                    chart.axisLeft.setLabelCount(count, true)
                    chart.notifyDataSetChanged()
                }
            }
        }.apply {
            isFillViewport = true
            addView(content, android.widget.FrameLayout.LayoutParams(-1, -1))
        }
        render()
        return viewport
    }
    override fun onUpdateProperties(changedProps: MutableMap<String, Any>?) { render() }
    override fun onDestroy() { host?.removeAllViews(); host = null; detail = null }
    private fun color(key: String, fallback: Int): Int {
        val raw = (properties["styles"] as? Map<*, *>)?.get(key) as? String ?: return fallback
        // AGenUI tokens use CSS RGBA; Android's parser expects ARGB.
        val argb = if (raw.startsWith("#") && raw.length == 9) "#${raw.substring(7)}${raw.substring(1, 7)}" else raw
        return runCatching { Color.parseColor(argb) }.getOrDefault(fallback)
    }
    private fun render() {
        val host = host ?: return
        val context = host.context
        val nextKind = properties["chartType"] as? String ?: ""
        if (kind != nextKind) selected = null
        kind = nextKind
        model = (properties["data"] as? Map<*, *>)?.let { GeneratedChart.parse(kind, JSONObject(it).toString()) }
        host.removeAllViews()
        val text = color("color", Color.DKGRAY)
        val grid = color("chart-grid-color", Color.LTGRAY)
        val status = TextView(context).apply { setTextColor(text); textSize = 12f; maxLines = 2 }
        detail = status
        fun empty(message: String) { status.text = message; host.addView(status) }
        val data = model ?: return empty(appString(R.string.generated_chart_component_chart_data_is_unavailable))
        if (data.count == 0) return empty(appString(R.string.generated_chart_component_no_chart_data))
        val circular = kind == "pie" || kind == "donut"
        if (circular && data.series[0].data.all { it.value == 0.0 }) return empty(appString(R.string.generated_chart_component_no_positive_values_to_display))
        val colors = (1..8).map { color("chart-series-$it-color", Color.BLUE) }
        val chart: Chart<*> = if (circular) {
            PieChart(context).apply {
                val entries = data.series[0].data.mapIndexed { i, point -> PieEntry(point.value.toFloat(), data.displayLabel(i)) }
                val set = PieDataSet(entries, "").apply { setColors(colors); setDrawValues(false); sliceSpace = 2f }
                this.data = PieData(set)
                isDrawHoleEnabled = kind == "donut"; holeRadius = 58f; setHoleColor(Color.TRANSPARENT)
                setDrawEntryLabels(false); isRotationEnabled = false; setDrawCenterText(false)
            }
        } else {
            val cartesian: BarLineChartBase<*> = if (kind == "bar") {
                BarChart(context).apply {
                    val width = 0.8f / data.series.size
                    val sets = data.series.mapIndexed { index, series ->
                        BarDataSet(series.data.mapIndexed { i, point -> BarEntry(i - 0.4f + (index + 0.5f) * width, point.value.toFloat()) }, data.displayName(index)).apply {
                            color = colors[index]; setDrawValues(false)
                        }
                    }
                    this.data = BarData(sets).apply { barWidth = width * 0.9f }
                }
            } else {
                LineChart(context).apply {
                    val sets = data.series.mapIndexed { index, series ->
                        LineDataSet(series.data.mapIndexed { i, point -> Entry(i.toFloat(), point.value.toFloat()) }, data.displayName(index)).apply {
                            color = colors[index]; setCircleColor(colors[index]); lineWidth = 2f; circleRadius = 3f
                            setDrawCircleHole(false); setDrawValues(false)
                        }
                    }
                    this.data = LineData(sets)
                }
            }
            cartesian.apply {
                axisRight.isEnabled = false; isDragEnabled = false; setScaleEnabled(false); isDoubleTapToZoomEnabled = false
                xAxis.apply {
                    position = XAxis.XAxisPosition.BOTTOM; granularity = 1f
                    axisMinimum = -0.5f; axisMaximum = data.count - 0.5f
                    valueFormatter = object : ValueFormatter() {
                        override fun getFormattedValue(value: Float): String = value.roundToInt().let { if (it in 0 until data.count) data.displayLabel(it) else "" }
                    }
                    setLabelCount(minOf(5, data.count), false)
                    textColor = text; axisLineColor = grid; setDrawGridLines(false)
                }
                val values = data.series.flatMap { series -> series.data.map { it.value } }
                val low = minOf(0.0, values.minOrNull() ?: 0.0).toFloat()
                val high = maxOf(0.0, values.maxOrNull() ?: 0.0).toFloat()
                axisLeft.apply {
                    axisMinimum = low; axisMaximum = if (high == low) low + 1f else high
                    textColor = text; gridColor = grid; setDrawAxisLine(false)
                    val density = context.resources.displayMetrics.density
                    val height = maxOf(160f, (host.layoutParams?.height ?: 0) / density)
                    val footer = detail?.let { (it.lineHeight * it.maxLines) / density + 8 } ?: 48f
                    setLabelCount(((height - footer - 64) / 24).toInt().coerceIn(2, 5), true)
                    valueFormatter = object : ValueFormatter() {
                        override fun getFormattedValue(value: Float): String {
                            val magnitude = kotlin.math.abs(value)
                            if (magnitude > 0 && magnitude < 0.01f) return DecimalFormat("0.##E0").format(value)
                            val (scale, suffix) = when {
                                magnitude >= 1e9f -> 1e9f to "B"
                                magnitude >= 1e6f -> 1e6f to "M"
                                magnitude >= 1e3f -> 1e3f to "K"
                                else -> 1f to ""
                            }
                            return NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(value / scale) + suffix
                        }
                    }
                }
            }
        }
        chart.apply {
            description.isEnabled = false
            legend.textColor = text; legend.isWordWrapEnabled = true; legend.setDrawInside(false)
            legend.isEnabled = !circular || data.count <= 8
            setNoDataText(appString(R.string.generated_chart_component_no_chart_data)); setNoDataTextColor(text); setBackgroundColor(Color.TRANSPARENT)
            setOnChartValueSelectedListener(this@GeneratedChartComponent)
            contentDescription = ((properties["accessibility"] as? Map<*, *>)?.get("label") as? String ?: appString(R.string.generated_chart_component_1_s_chart, kind)) + ". " +
                data.series.mapIndexed { index, series -> data.displayName(index) + ": " + series.data.mapIndexed { i, point -> appString(R.string.generated_chart_component_1_s_2_s, data.displayLabel(i), number.format(point.value)) }.joinToString(", ") }.joinToString(". ")
        }
        val density = context.resources.displayMetrics.density
        val height = maxOf(host.layoutParams?.height ?: 0, (160 * density).toInt())
        host.addView(chart, LinearLayout.LayoutParams(-1, height - (48 * density).toInt()))
        host.addView(status, LinearLayout.LayoutParams(-1, (48 * context.resources.displayMetrics.density).toInt()))
        updateDetail(); chart.invalidate()
    }
    private fun updateDetail() {
        val data = model
        val (series, point) = selected ?: (-1 to -1)
        detail?.text = if (data != null && series in data.series.indices && point in data.series[series].data.indices)
            appString(R.string.generated_chart_component_1_s_2_s_3, data.displayName(series), data.displayLabel(point), number.format(data.series[series].data[point].value))
        else appString(R.string.generated_chart_component_tap_a_point_to_inspect)
    }
    override fun onValueSelected(entry: Entry?, highlight: Highlight?) {
        highlight ?: return
        selected = highlight.dataSetIndex to highlight.x.roundToInt(); updateDetail()
    }
    override fun onNothingSelected() { selected = null; updateDetail() }
}


private fun GeneratedChart.displayLabel(index: Int): String = label(index) ?: ai.impo.interfaceInteger(index + 1)

private fun GeneratedChart.displayName(index: Int): String = name(index) ?: appString(R.string.chart_series_number, index + 1)
