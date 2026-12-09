package com.llama.llamalarm

import com.llama.llamalarm.data.AlarmList
import com.llama.llamalarm.data.AlarmRepository
import com.llama.llamalarm.data.JsonStore
import com.llama.llamalarm.domain.Alarm
import com.llama.llamalarm.domain.AlarmType
import com.llama.llamalarm.domain.OccurrenceCalculator
import com.llama.llamalarm.domain.RepeatDays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate

class AlarmRepositoryTest {

    private fun repository(): AlarmRepository {
        val file = File.createTempFile("llamalarm-test", ".json").apply { delete() }
        val store = JsonStore(file, AlarmList.serializer()) { AlarmList() }
        return AlarmRepository(store, CoroutineScope(Dispatchers.Unconfined))
    }

    @Test
    fun `deleted alarm can be restored`() = runBlocking {
        val repo = repository()
        val alarm = repo.create(
            Alarm(
                id = "",
                label = "Test",
                hour = 7,
                minute = 30,
                type = AlarmType.RECURRING,
                repeatDaysMask = RepeatDays.allMask(),
            )
        )

        val removed = repo.delete(alarm.id)
        assertNotNull(removed)
        assertTrue(repo.alarms.value.isEmpty())

        repo.restore(removed!!)
        assertEquals(listOf(alarm.id), repo.alarms.value.map { it.id })
        assertEquals("Test", repo.alarms.value.single().label)
    }

    @Test
    fun `enabling an old one shot moves it to a future date`() = runBlocking {
        val repo = repository()
        val alarm = repo.create(
            Alarm(
                id = "",
                hour = 6,
                minute = 15,
                type = AlarmType.ONE_SHOT,
                dateIso = LocalDate.now().minusDays(3).toString(),
                enabled = false,
            )
        )
        assertNull(OccurrenceCalculator.nextOccurrence(alarm, Instant.now()))

        repo.setEnabled(alarm.id, true)

        val enabled = repo.get(alarm.id)!!
        assertTrue(!enabled.date!!.isBefore(LocalDate.now()))
        assertNotNull(OccurrenceCalculator.nextOccurrence(enabled, Instant.now()))
        assertTrue(enabled.enabled)
    }

    @Test
    fun `pause clears a pending skip and clearing the pause resets everything`() = runBlocking {
        val repo = repository()
        val alarm = repo.create(
            Alarm(
                id = "",
                hour = 7,
                minute = 0,
                type = AlarmType.RECURRING,
                repeatDaysMask = RepeatDays.allMask(),
                skipNextAt = 123L,
            )
        )

        repo.pause(alarm.id, LocalDate.now().plusDays(1), LocalDate.now().plusDays(3))
        assertNull(repo.get(alarm.id)!!.skipNextAt)

        repo.clearPause(alarm.id)
        assertNull(repo.get(alarm.id)!!.pauseStartIso)
        assertNull(repo.get(alarm.id)!!.pauseEndIso)
        assertNull(repo.get(alarm.id)!!.skipNextAt)
    }
}
