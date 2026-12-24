package org.geocrew.android.walk.team

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.service.notification.StatusBarNotification
import org.geocrew.android.EXTRA_TEAM_PAGE
import org.geocrew.android.EXTRA_TEAM_PROJECT
import org.geocrew.android.MainActivity
import org.geocrew.android.R
import org.geocrew.android.TeamLink
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A team project that stays connected in the background: turned on on the team's page, it tells of a call for help and a message with the app away. */
class BackgroundWalk : Walk() {
    @Test
    fun toldWhileAway() {
        val sample = Sample(look.chinese)
        val mate = Mate.inTeamOf(this, sample)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        see(R.string.team_background)
        shot("off")
        tap(R.string.team_background)
        val standing = words(R.string.team_background_on, sample.project)
        until("the notification that it is connected", seconds = 30) { told().any { it.title() == standing } }
        shot("on")

        val called = words(R.string.call_help_by, mate.name)
        val wrote = words(R.string.team_news_direct, mate.name)
        Phone.automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        val end = System.nanoTime() + 10_000_000_000
        while (graph.inFront && System.nanoTime() < end) Thread.sleep(100)
        mate.write(if (look.chinese) "你在哪" else "Where are you")
        val call = mate.callForHelp("", Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.01)
        waitFor("the call for help and the message") { said -> called in said && wrote in said }
        // Over, it is taken away by itself.
        mate.end(call)
        waitFor("the call for help gone") { said -> called !in said && wrote in said }

        // Its notification tapped opens the page it is about.
        // In the activity that is there (single top, clear top), by the action the test started it with: it loses sight of any other.
        Phone.context.startActivity(
            Intent(Phone.context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_TEAM_PROJECT, sample.project).putExtra(EXTRA_TEAM_PAGE, TeamLink.Page.CALLS.name),
        )
        see(R.string.call_help_hold, seconds = 30)
        shot("opened")
        back()
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        tap(R.string.team_background)
        until("the service gone") { told().none { it.title() == standing } }
    }

    private fun told(): List<StatusBarNotification> = Phone.context.getSystemService(NotificationManager::class.java).activeNotifications.toList()

    private fun StatusBarNotification.title() = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    // Without the app on the screen there is nothing for the test's own clock to wait on.
    private fun waitFor(what: String, met: (List<String?>) -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (true) {
            val said = told().map { it.title() }
            if (met(said)) return
            if (System.nanoTime() > end) throw AssertionError("waited for $what; the notifications: $said")
            Thread.sleep(200)
        }
    }
}
