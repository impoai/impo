package ai.impo

import org.junit.rules.ExternalResource
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

internal class TestAppCatalog(override val locale: Locale = Locale.US) : ExternalResource(), InterfaceCatalog {
    private val resources by lazy {
        val qualifier = when (locale.toLanguageTag()) {
            "zh-CN" -> "values-zh"
            "zh-TW" -> "values-b+zh+Hant"
            else -> "values"
        }
        val folder = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { it.resolve("android/app/src/main/res/$qualifier") }
            .first { it.resolve("strings.xml").isFile }
        val channel = folder.resolve("../../../${BuildConfig.DISTRIBUTION}/res/$qualifier")
        val files = listOf(folder, channel).flatMap { it.listFiles { file -> file.isFile && stringFiles.matches(file.name) }.orEmpty().sortedBy { file -> file.name } }
        buildMap {
            for (file in files) for (element in DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.elements()) {
                val name = element.getAttribute("name")
                check(put(name, element) == null) { "$qualifier/${file.name}: duplicate resource $name" }
            }
        }
    }
    private val stringFiles = Regex("strings(_[a-z0-9_]+)?\\.xml")
    private val strings by lazy { R.string::class.java.fields.associate { it.getInt(null) to it.name } }
    private val plurals by lazy { R.plurals::class.java.fields.associate { it.getInt(null) to it.name } }

    override fun before() { AppLocale.catalog = this }
    override fun text(id: Int, args: Array<out Any>): String = format(resources.getValue(strings.getValue(id)), args)
    override fun quantity(id: Int, quantity: Int, args: Array<out Any>): String {
        val variants = resources.getValue(plurals.getValue(id)).elements()
        val category = if (quantity == 1 && locale.language == "en") "one" else "other"
        return format(variants.firstOrNull { it.getAttribute("quantity") == category }
            ?: variants.first { it.getAttribute("quantity") == "other" }, args)
    }

    override fun array(id: Int): Array<String> {
        val name = R.array::class.java.fields.single { it.getInt(null) == id }.name
        return resources.getValue(name).elements().map { format(it, emptyArray()) }.toTypedArray()
    }

    override fun list(values: Collection<String>): String = when (values.size) {
        0, 1 -> values.firstOrNull().orEmpty()
        else -> if (locale.language == "zh") values.joinToString("、")
            else values.toList().dropLast(1).joinToString(", ") + " and " + values.last()
    }

    override fun datePattern(skeleton: String, locale: Locale): String = when (skeleton) {
        "Hm" -> "HH:mm"
        "hm" -> "h:mm a"
        "Md" -> "M/d"
        "yMd" -> "M/d/yyyy"
        "yMMMd" -> "MMM d, yyyy"
        "EEEEMMMMd" -> "EEEE, MMMM d"
        "EEEE" -> "EEEE"
        "MMMdjm" -> "MMM d · HH:mm"
        "MMMdjms" -> "MMM d · HH:mm:ss"
        "EEEMMMdjmz" -> "EEE, MMM d · HH:mm z"
        "MMMMd" -> "MMMM d"
        else -> if (locale.language == "zh") "M月d日" else "MMM d"
    }

    private fun format(element: Element, args: Array<out Any>): String {
        val value = element.textContent.removeSurrounding("\"")
            .replace("\\n", "\n").replace("\\t", "\t").replace("\\'", "'").replace("\\\"", "\"")
        return if (args.isEmpty()) value else String.format(locale, value, *args)
    }

    private fun Element.elements() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
}
