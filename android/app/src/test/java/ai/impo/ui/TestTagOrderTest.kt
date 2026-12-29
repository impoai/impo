package ai.impo.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class TestTagOrderTest {
    private fun closing(source: String, open: Int): Int {
        var depth = 0
        for (i in open until source.length) when (source[i]) {
            '(', '{', '[' -> depth++
            ')', '}', ']' -> if (--depth == 0) return i + 1
        }
        return source.length
    }

    private fun lostTags(source: String): List<Int> = Regex("""\.clearAndSetSemantics\s*\{""").findAll(source).filter { match ->
        var i = closing(source, match.range.last)
        var tagged = false
        while (true) {
            while (i < source.length && source[i].isWhitespace()) i++
            if (i >= source.length || source[i] != '.') break
            var end = i + 1
            while (end < source.length && (source[end].isLetterOrDigit() || source[end] == '_')) end++
            if (source.substring(i + 1, end) == "testTag") tagged = true
            i = end
            while (true) {
                while (i < source.length && source[i] == ' ') i++
                if (i < source.length && source[i] in "({") i = closing(source, i) else break
            }
        }
        tagged
    }.map { match -> source.substring(0, match.range.first).count { it == '\n' } + 1 }.toList()

    @Test fun theScanFindsOnlyATagThatFollowsClearedSemantics() {
        assertEquals(listOf(1), lostTags("Modifier.clickable { }.clearAndSetSemantics { role = Role.Tab }\n    .testTag(\"nav.\${tab.route}\").padding(4.dp)"))
        assertEquals(listOf(2), lostTags("Row(\nModifier.clearAndSetSemantics { selected = chosen }.padding(4.dp) { }.testTag(tag), content)"))
        assertEquals(emptyList<Int>(), lostTags("Modifier.testTag(\"a\").clearAndSetSemantics { contentDescription = d }.padding(4.dp)"))
        assertEquals(emptyList<Int>(), lostTags("Box(Modifier.clearAndSetSemantics { testTag = tag }) {\n    Text(\"x\", Modifier.testTag(\"inner\"))\n}"))
    }

    @Test fun noScreenPutsATestTagAfterClearAndSetSemantics() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "android/app/src/main/java").isDirectory }
        val lost = listOf("android/app/src/main/java", "android/voiceinput/src/main").flatMap { dir ->
            File(root, dir).walkTopDown().filter { it.extension == "kt" }.flatMap { file -> lostTags(file.readText()).map { "${file.relativeTo(root)}:$it" } }.toList()
        }
        assertEquals("Compose drops a testTag that comes after clearAndSetSemantics in the same chain: put it before", emptyList<String>(), lost)
    }
}
