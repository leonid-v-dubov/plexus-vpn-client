package ing.plexus.vpn.core.control

/** Platform-neutral night-saver window arithmetic. Times are minutes after
 * local midnight; windows crossing midnight are supported. An equal start and
 * end is deliberately inactive so an accidentally collapsed picker never
 * becomes a surprise 24h traffic restriction. */
object NightSaverSchedule {
    const val DefaultStartMinute = 0
    const val DefaultEndMinute = 6 * 60
    const val MinutesPerDay = 24 * 60

    fun normalize(minuteOfDay: Int): Int {
        val modulo = minuteOfDay % MinutesPerDay
        return if (modulo < 0) modulo + MinutesPerDay else modulo
    }

    fun isActive(startMinute: Int, endMinute: Int, minuteOfDay: Int): Boolean {
        val start = normalize(startMinute)
        val end = normalize(endMinute)
        if (start == end) return false
        val minute = normalize(minuteOfDay)
        return if (start < end) {
            minute >= start && minute < end
        } else {
            minute >= start || minute < end
        }
    }

    /** Whole minutes until the next schedule edge. The target is the window end
     * while inside the window and the next start while outside it. Seconds are
     * deliberately left to the platform caller so this stays easy to test as
     * minute-of-day arithmetic. */
    fun minutesUntilBoundary(startMinute: Int, endMinute: Int, minuteOfDay: Int): Int? {
        val start = normalize(startMinute)
        val end = normalize(endMinute)
        if (start == end) return null
        val minute = normalize(minuteOfDay)
        val target = if (isActive(start, end, minute)) end else start
        val delta = (target - minute + MinutesPerDay) % MinutesPerDay
        return if (delta == 0) MinutesPerDay else delta
    }
}
