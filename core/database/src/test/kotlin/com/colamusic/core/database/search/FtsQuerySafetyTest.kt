package com.colamusic.core.database.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FtsQuerySafetyTest {

    @Test
    fun `strips caret and special FTS4 syntax chars`() {
        assertEquals("jay* chou*", FtsQuery.build("^jay+ (chou)?"))
    }

    @Test
    fun `lowercases uppercase FTS4 boolean keywords so MATCH never throws`() {
        val q = FtsQuery.build("OR NOT AND NEAR")
        assertEquals("or* not* and* near*", q)
        assertFalse(q.contains("AND"))
        assertFalse(q.contains("OR"))
        assertFalse(q.contains("NOT"))
    }
}
