package com.llama.llamalarm.data

import com.llama.llamalarm.domain.Alarm
import com.llama.llamalarm.domain.AlarmDefaults
import com.llama.llamalarm.domain.AlarmType
import com.llama.llamalarm.domain.AppSettings
import com.llama.llamalarm.domain.OccurrenceCalculator
import com.llama.llamalarm.domain.RingInstance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Serializable
data class AlarmList(val alarms: List<Alarm> = emptyList())

@Serializable
data class InstanceList(val instances: List<RingInstance> = emptyList())

class AlarmRepository(
    private val store: JsonStore<AlarmList>,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val _alarms = MutableStateFlow<List<Alarm>>(emptyList())
    val alarms: StateFlow<List<Alarm>> = _alarms.asStateFlow()

    init {
        // Small JSON file; load synchronously so scheduling on app start sees the alarms.
        _alarms.value = store.read().alarms
    }

    fun get(id: String): Alarm? = _alarms.value.firstOrNull { it.id == id }

    suspend fun upsert(alarm: Alarm): Alarm = mutex.withLock {
        val now = System.currentTimeMillis()
        val normalized = alarm.copy(
            updatedAt = now,
            createdAt = if (alarm.createdAt == 0L) now else alarm.createdAt,
        )
        val next = _alarms.value.filterNot { it.id == normalized.id } + normalized
        store.write(AlarmList(next))
        _alarms.value = next
        normalized
    }

    suspend fun delete(id: String): Alarm? = mutex.withLock {
        val existing = _alarms.value.firstOrNull { it.id == id } ?: return@withLock null
        val next = _alarms.value.filterNot { it.id == id }
        store.write(AlarmList(next))
        _alarms.value = next
        existing
    }

    suspend fun restore(alarm: Alarm) = mutex.withLock {
        val next = _alarms.value.filterNot { it.id == alarm.id } + alarm
        store.write(AlarmList(next))
        _alarms.value = next
    }

    suspend fun create(alarm: Alarm): Alarm = upsert(alarm.copy(id = UUID.randomUUID().toString()))

    suspend fun setEnabled(id: String, enabled: Boolean) {
        val alarm = get(id) ?: return
        var updated = alarm.copy(enabled = enabled)
        if (enabled) {
            // A stale skip/pause can make an alarm appear to "not turn on" because there is no
            // schedulable next occurrence. Clear them only when they no longer apply.
            updated = clearStaleSkipAndPause(updated)
            // An old one-shot alarm keeps its past date once it has fired and been disabled. When
            // the user turns it back on, move it to the next occurrence of its time instead of
            // leaving it impossible to schedule (which looked like the switch refusing to stay on).
            if (updated.type == AlarmType.ONE_SHOT) {
                val nowLocal = Instant.now().atZone(ZoneId.systemDefault())
                val candidate = updated.date?.let {
                    java.time.LocalDateTime.of(it, updated.time).atZone(ZoneId.systemDefault())
                }
                if (candidate == null || !candidate.toInstant().isAfter(nowLocal.toInstant())) {
                    updated = updated.copy(
                        dateIso = AlarmDefaults.dateForTime(updated.hour, updated.minute).toString(),
                        skipNextAt = null,
                    )
                }
            }
        }
        upsert(updated)
    }

    /** Clear skip/pause fields that no longer affect scheduling, returning the current alarm. */
    suspend fun resetStaleState(
        id: String,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Alarm? {
        val alarm = get(id) ?: return null
        val updated = clearStaleSkipAndPause(alarm, now, zone)
        if (updated == alarm) return alarm
        return upsert(updated)
    }

    private fun clearStaleSkipAndPause(alarm: Alarm, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Alarm {
        var updated = alarm
        val nextIgnoringSkip = OccurrenceCalculator.nextOccurrenceIgnoringSkip(updated, now, zone)
        val next = OccurrenceCalculator.nextOccurrence(updated, now, zone)
        if (updated.skipNextAt != null) {
            val skipStillApplies = next != null && nextIgnoringSkip != null && next != nextIgnoringSkip
            if (!skipStillApplies) updated = updated.copy(skipNextAt = null)
        }
        val pauseEnd = updated.pauseEnd
        if (pauseEnd != null && pauseEnd.isBefore(now.atZone(zone).toLocalDate())) {
            // Keep an active/today pause; clear one that is fully in the past.
            if (!updated.isPausedOn(now.atZone(zone).toLocalDate())) {
                updated = updated.copy(pauseStartIso = null, pauseEndIso = null)
            }
        }
        return updated
    }

    /** Skips the next scheduled occurrence; a one-shot alarm is simply turned off. */
    suspend fun skipNext(id: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        val alarm = get(id) ?: return
        // While the alarm is paused there is no real upcoming occurrence to skip, so a stale
        // notification dismissal must not leave a skip marker for the first post-pause ring.
        if (alarm.isPausedOn(now.atZone(zone).toLocalDate())) return
        if (alarm.type == AlarmType.ONE_SHOT) {
            upsert(alarm.copy(enabled = false, skipNextAt = null))
            return
        }
        val next = OccurrenceCalculator.nextOccurrenceIgnoringSkip(alarm, now, zone) ?: return
        upsert(alarm.copy(skipNextAt = next.toEpochMilli()))
    }

    suspend fun pause(id: String, start: LocalDate, end: LocalDate) {
        val alarm = get(id) ?: return
        if (end.isBefore(start)) return
        // A pause suppresses its own occurrences, so any pending "skip next" is redundant and
        // would otherwise show up as "next occurrence skipped" after the pause ends.
        upsert(
            alarm.copy(
                pauseStartIso = start.toString(),
                pauseEndIso = end.toString(),
                skipNextAt = null,
            )
        )
    }

    suspend fun clearPause(id: String) {
        get(id)?.let {
            upsert(it.copy(pauseStartIso = null, pauseEndIso = null, skipNextAt = null))
        }
    }

    /** Updates the cached next trigger. Ignored when the alarm was deleted concurrently. */
    suspend fun updateNextTrigger(id: String, nextTriggerAt: Long?, zone: ZoneId = ZoneId.systemDefault()) {
        val alarm = get(id) ?: return
        if (alarm.nextTriggerAt == nextTriggerAt) return
        // Don't overwrite user edits made while we were computing.
        upsert(alarm.copy(nextTriggerAt = nextTriggerAt))
    }

    /**
     * Called after an instance resolves. For one-shot alarms the alarm is disabled; recurring
     * alarms clear the consumed skip marker and any pause window that has finished.
     */
    suspend fun onInstanceResolved(id: String, instanceTriggerAt: Long) {
        val alarm = get(id) ?: return
        var updated = alarm
        if (alarm.type == com.llama.llamalarm.domain.AlarmType.ONE_SHOT) {
            updated = updated.copy(enabled = false)
        }
        if (alarm.skipNextAt == instanceTriggerAt) {
            updated = updated.copy(skipNextAt = null)
        }
        val pauseEnd = updated.pauseEnd
        if (pauseEnd != null) {
            val rangLocalDate = Instant.ofEpochMilli(instanceTriggerAt)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
            // A pause that has ended (or is ending on the day this alarm rang) should not linger
            // on the alarm after it has done its job.
            if (!pauseEnd.isAfter(rangLocalDate)) {
                updated = updated.copy(pauseStartIso = null, pauseEndIso = null)
            }
        }
        if (updated != alarm) upsert(updated)
    }
}

class SettingsRepository(
    private val store: JsonStore<AppSettings>,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    init {
        val loaded = store.read()
        // v1 changed the vibrate default from on to off; apply it once to existing installs.
        _settings.value = if (loaded.settingsVersion < 1) {
            val migrated = loaded.copy(vibrate = false, settingsVersion = 1)
            store.write(migrated)
            migrated
        } else {
            loaded
        }
    }

    fun current(): AppSettings = _settings.value

    suspend fun update(transform: (AppSettings) -> AppSettings) = mutex.withLock {
        val next = transform(_settings.value)
        withContext(Dispatchers.IO) { store.write(next) }
        _settings.value = next
    }
}

class InstanceRepository(
    private val store: JsonStore<InstanceList>,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val _instances = MutableStateFlow<List<RingInstance>>(emptyList())
    val instances: StateFlow<List<RingInstance>> = _instances.asStateFlow()

    init {
        _instances.value = store.read().instances
    }

    fun forAlarm(alarmId: String): RingInstance? =
        _instances.value.firstOrNull { it.alarmId == alarmId }

    fun ringing(): List<RingInstance> = _instances.value.filter { it.isRinging }

    suspend fun put(instance: RingInstance) = mutex.withLock {
        val next = _instances.value.filterNot { it.alarmId == instance.alarmId } + instance
        store.write(InstanceList(next))
        _instances.value = next
    }

    suspend fun remove(alarmId: String) = mutex.withLock {
        val next = _instances.value.filterNot { it.alarmId == alarmId }
        if (next.size != _instances.value.size) store.write(InstanceList(next))
        _instances.value = next
    }

    suspend fun replaceAll(instances: List<RingInstance>) = mutex.withLock {
        store.write(InstanceList(instances))
        _instances.value = instances
    }
}
