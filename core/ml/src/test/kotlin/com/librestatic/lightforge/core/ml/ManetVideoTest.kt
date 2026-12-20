package com.librestatic.lightforge.core.ml

import org.junit.Test
import org.junit.Assert.*

class ManetVideoTest {
    @Test fun samplesAreBoundedAndMonotone() {
        for (duration in listOf(1L,999L,15_000L,15_001L,72_000L,120_000L,3_600_000L)) {
            val times = sampleTimes(duration)
            assertTrue(times.size in 1..6)
            assertTrue(times.all { it in 0 until duration*1000L })
            assertEquals(times, times.distinct().sorted())
        }
        assertEquals(listOf(1_000_000L),sampleTimes(2000L))
        assertEquals(6,sampleTimes(Long.MAX_VALUE).size)
        assertEquals(1,sampleTimes(0L).size)
    }
}
