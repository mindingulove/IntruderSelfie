package com.tharunbirla.intruderselfie

import org.junit.Assert.*
import org.junit.Test

class ActivityTimelineTest {
    @Test fun requiresOptInUsageAccessUnlockAndNonOwner() {
        for (mask in 0..15) {
            assertEquals(mask == 15, shouldLogActivity(mask and 1 != 0, mask and 2 != 0,
                mask and 4 != 0, mask and 8 != 0))
        }
    }

    @Test fun lastVisitStopsAtLockAndIgnoresOtherSessions() {
        val events = sequenceOf(UsageChange(1, "before", null, true),
            UsageChange(12, "one", "Home", true),
            UsageChange(18, "two", "View", true),
            UsageChange(19, "one", "Home", false),
            UsageChange(20, "after", null, true))
        assertEquals(listOf(AppVisit(12, 18, "one", "Home"), AppVisit(18, 20, "two", "View")),
            visitsBetween(10, 20, events))
    }

    @Test fun duplicateResumeAndBackgroundGapsDoNotInflateDurations() {
        val events = sequenceOf(UsageChange(10, "one", "List", true),
            UsageChange(12, "one", "List", true), UsageChange(15, "one", "Detail", true),
            UsageChange(16, "one", "List", false), UsageChange(19, "one", "Detail", false),
            UsageChange(24, "one", "List", true), UsageChange(26, "one", null, false))
        assertEquals(listOf(AppVisit(10, 15, "one", "List"), AppVisit(15, 19, "one", "Detail"),
            AppVisit(24, 26, "one", "List")), visitsBetween(10, 30, events))
    }

    @Test fun noEventsNeverInventAForegroundApp() {
        assertTrue(visitsBetween(10, 20, emptySequence()).isEmpty())
        assertTrue(visitsBetween(10, 20, sequenceOf(UsageChange(15, "one", null, false))).isEmpty())
    }
}
