package com.librestatic.lightforge

import org.junit.Test
import java.time.*

class ManetRetryScheduleTest {
    private val zone=ZoneId.of("Asia/Shanghai")
    private val start=LocalDateTime.of(2026,1,31,2,5)
    private fun next(mode:Int,now:LocalDateTime)=RetrySchedule.next(mode,start,now.atZone(zone))?.let {
        Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime()
    }
    @Test fun disabledOrOneShot(){
        check(next(0,start.minusDays(1))==null)
        check(next(1,start.minusMinutes(2))==start)
        check(next(1,start)==null)
    }
    @Test fun recurring(){
        check(next(2,start.plusDays(2))==start.plusDays(3))
        check(next(3,start.plusDays(8))==start.plusDays(14))
        check(next(4,start)==LocalDateTime.of(2026,2,28,2,5))
        check(next(4,start.plusMonths(1))==LocalDateTime.of(2026,3,31,2,5))
    }
}