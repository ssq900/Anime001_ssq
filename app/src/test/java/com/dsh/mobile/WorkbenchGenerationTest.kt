package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkbenchGenerationTest {
    @Test
    fun currentGenerationRemainsValidUntilAdvanced() {
        val generation = WorkbenchGeneration()
        val initial = generation.current()
        assertTrue(generation.isCurrent(initial))

        val next = generation.advance()
        assertEquals(next, generation.current())
        assertFalse(generation.isCurrent(initial))
        assertTrue(generation.isCurrent(next))
    }

    @Test
    fun repeatedAdvancesRejectAllEarlierCallbacks() {
        val generation = WorkbenchGeneration()
        val first = generation.current()
        val second = generation.advance()
        val third = generation.advance()

        assertFalse(generation.isCurrent(first))
        assertFalse(generation.isCurrent(second))
        assertTrue(generation.isCurrent(third))
    }
}
