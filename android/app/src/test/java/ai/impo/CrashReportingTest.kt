package ai.impo

import org.junit.Assert.*
import org.junit.Test

class CrashReportingTest {
    @Test fun fatalReportRetainsFramesAndTypesWithoutTextOrSuppressedData() {
        val error = IllegalStateException("private reply", java.io.IOException("notes.m4a?token=secret"))
        error.addSuppressed(IllegalArgumentException("private account"))
        val result = sanitizedCrash(error)
        assertEquals(IllegalStateException::class.java.name, result.message)
        assertArrayEquals(error.stackTrace, result.stackTrace)
        assertEquals(java.io.IOException::class.java.name, result.cause?.message)
        assertTrue(result.suppressed.isEmpty())
        assertFalse(result.stackTraceToString().contains("private"))
        assertFalse(result.stackTraceToString().contains("secret"))
        assertFalse(result.stackTraceToString().contains("notes.m4a"))
    }

    @Test fun cyclicCauseChainIsBounded() {
        val first = RuntimeException("private one")
        val second = RuntimeException("private two", first)
        first.initCause(second)
        var result: Throwable? = sanitizedCrash(first)
        var count = 0
        while (result != null) { count++; result = result.cause }
        assertEquals(8, count)
    }
}
