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

    @Test fun nonFatalReportGroupsByCodeAndCarriesTypesWithoutText() {
        val cause = java.io.IOException("notes.m4a?token=secret", IllegalStateException("private reply"))
        val result = nonFatalReport("rewind_end_failed", cause, "status=503 code=unavailable")
        assertEquals("rewind_end_failed status=503 code=unavailable", result.message)
        assertEquals("rewind_end_failed", result.stackTrace.single().methodName)
        assertEquals("ai.impo.NonFatal", result.stackTrace.single().className)
        assertEquals(java.io.IOException::class.java.name, result.cause?.message)
        assertArrayEquals(cause.stackTrace, result.cause?.stackTrace)
        assertFalse(result.stackTraceToString().contains("secret"))
        assertFalse(result.stackTraceToString().contains("private"))
        assertEquals("rewind_no_parts", nonFatalReport("rewind_no_parts", null, " ").message)
        assertNull(nonFatalReport("rewind_no_parts", null, null).cause)
        assertNotEquals(nonFatalReport("rewind_no_parts", null, null).stackTrace.single(), result.stackTrace.single())
    }
}
