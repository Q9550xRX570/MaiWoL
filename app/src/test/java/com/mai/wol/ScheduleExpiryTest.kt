package com.mai.wol

import com.mai.wol.automation.AlarmScheduler
import com.mai.wol.data.ScheduleEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleExpiryTest {

    private val now = 1_000_000L

    @Test
    fun onlyAPastOneTimeScheduleIsExpired() {
        val weekly = ScheduleEntity(deviceId = 1, hour = 7, minute = 30)
        assertFalse(AlarmScheduler.isExpired(weekly, now))
        assertTrue(AlarmScheduler.isExpired(weekly.copy(isOneTime = true, targetDateMillis = now), now))
        assertFalse(AlarmScheduler.isExpired(weekly.copy(isOneTime = true, targetDateMillis = now + 1), now))
    }
}
