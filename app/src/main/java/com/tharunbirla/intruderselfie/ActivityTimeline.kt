package com.tharunbirla.intruderselfie

internal data class UsageChange(val time: Long, val app: String, val screen: String?, val opened: Boolean)
internal data class AppVisit(val start: Long, val end: Long, val app: String, val screen: String?)

internal fun shouldLogActivity(enabled: Boolean, granted: Boolean, unlocked: Boolean, alert: Boolean) =
    enabled && granted && unlocked && alert

// Foreground transitions are observations. They cannot identify what someone typed or read.
internal fun visitsBetween(start: Long, end: Long, changes: Sequence<UsageChange>): List<AppVisit> {
    val visits = mutableListOf<AppVisit>()
    var active: UsageChange? = null
    fun finish(at: Long) {
        val current = active ?: return
        if (at > current.time) visits.add(AppVisit(current.time, at, current.app, current.screen))
        active = null
    }
    for (change in changes) {
        if (change.time < start || change.time >= end) continue
        val current = active
        if (change.opened) {
            if (current?.app == change.app && current.screen == change.screen) continue
            finish(change.time)
            active = change
        } else if (current?.app == change.app &&
            (change.screen == null || change.screen == current.screen)) {
            finish(change.time)
        }
    }
    finish(end)
    return visits
}
