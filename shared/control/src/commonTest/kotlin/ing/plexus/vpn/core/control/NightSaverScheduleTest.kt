package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NightSaverScheduleTest {
    @Test
    fun sameDayWindowContainsOnlyItsInterval() {
        assertTrue(NightSaverSchedule.isActive(0, 360, 0))
        assertTrue(NightSaverSchedule.isActive(0, 360, 359))
        assertFalse(NightSaverSchedule.isActive(0, 360, 360))
        assertFalse(NightSaverSchedule.isActive(0, 360, 23 * 60))
    }

    @Test
    fun overnightWindowWrapsMidnight() {
        assertTrue(NightSaverSchedule.isActive(22 * 60, 6 * 60, 23 * 60))
        assertTrue(NightSaverSchedule.isActive(22 * 60, 6 * 60, 0))
        assertTrue(NightSaverSchedule.isActive(22 * 60, 6 * 60, 5 * 60 + 59))
        assertFalse(NightSaverSchedule.isActive(22 * 60, 6 * 60, 12 * 60))
    }

    @Test
    fun collapsedWindowIsInactive() {
        assertFalse(NightSaverSchedule.isActive(60, 60, 60))
        assertFalse(NightSaverSchedule.isActive(60, 60, 0))
    }

    @Test
    fun boundaryDistanceFollowsTheNextScheduleEdge() {
        assertEquals(260, NightSaverSchedule.minutesUntilBoundary(0, 360, 100))
        assertEquals(960, NightSaverSchedule.minutesUntilBoundary(0, 360, 8 * 60))
        assertEquals(7 * 60, NightSaverSchedule.minutesUntilBoundary(22 * 60, 6 * 60, 23 * 60))
        assertEquals(10 * 60, NightSaverSchedule.minutesUntilBoundary(22 * 60, 6 * 60, 12 * 60))
        assertEquals(null, NightSaverSchedule.minutesUntilBoundary(60, 60, 60))
    }
}
