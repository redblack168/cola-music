package com.colamusic.core.common

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultTest {

    @Test
    fun `outcome wraps normal return in Success`() {
        val r = outcome { 42 }
        assertTrue(r is Outcome.Success)
        assertEquals(42, r.valueOrNull())
    }

    @Test
    fun `outcome wraps Exception in Failure`() {
        val r = outcome { throw IllegalStateException("boom") }
        assertTrue(r is Outcome.Failure)
        assertEquals("boom", (r as Outcome.Failure).message)
    }

    @Test(expected = CancellationException::class)
    fun `outcome rethrows CancellationException instead of swallowing it`() {
        outcome { throw CancellationException("cancelled") }
    }
}
