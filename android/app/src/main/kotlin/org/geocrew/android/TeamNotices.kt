package org.geocrew.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import java.text.DateFormat
import java.util.Date
import org.geocrew.core.sync.News
import org.geocrew.core.sync.NewsKind
import org.geocrew.storage.NewsStep

/** Whether news of this kind sounds as an alarm does, the ringer off too, until it is looked at: someone may be in danger. */
internal val NewsKind.rings: Boolean get() = this == NewsKind.HELP || this == NewsKind.LATE

/** The page of the project news of this kind leads to. */
internal val NewsKind.page: TeamLink.Page
    get() = when (this) {
        NewsKind.HELP, NewsKind.LATE, NewsKind.BACK, NewsKind.ROLL, NewsKind.MISSING -> TeamLink.Page.CALLS
        NewsKind.MENTION, NewsKind.DIRECT -> TeamLink.Page.CHAT
        NewsKind.TASK -> TeamLink.Page.TASKS
        NewsKind.RETURNED -> TeamLink.Page.REVIEWS
        // There the app asks whether it was the user, and can sign the device out.
        NewsKind.DEVICE, NewsKind.CODE -> TeamLink.Page.MAP
    }

/** What news [n] from [name] says: a title, and a line under it. */
internal fun newsWords(context: Context, n: News, name: String): Pair<String, String> {
    val who = name.ifEmpty { context.getString(R.string.call_someone) }
    val due = clock(n.due?.toString())
    return when (n.kind) {
        NewsKind.HELP -> context.getString(R.string.call_help_by, who) to n.text.ifEmpty { context.getString(R.string.team_news_help_text) }
        NewsKind.LATE -> context.getString(R.string.call_outing_late, who, due) to n.text
        NewsKind.BACK -> context.getString(R.string.call_outing_mine) to context.getString(R.string.call_outing_late_mine)
        NewsKind.ROLL -> context.getString(R.string.call_strip_roll, who) to listOf(n.text, context.getString(R.string.call_roll_by_when, due).takeIf { due.isNotEmpty() }).filterNot { it.isNullOrEmpty() }
            .joinToString(" · ").ifEmpty { context.getString(R.string.team_news_roll_text) }
        NewsKind.MISSING -> context.getString(R.string.call_strip_roll_late, n.count) to n.text
        NewsKind.MENTION -> context.getString(R.string.team_news_mention, who) to n.text
        NewsKind.DIRECT -> context.getString(R.string.team_news_direct, who) to n.text.ifEmpty { context.getString(R.string.team_news_file) }
        NewsKind.TASK -> context.getString(R.string.task_news, who, n.text) to ""
        NewsKind.RETURNED -> context.resources.getQuantityString(R.plurals.review_news, n.count, n.count) to context.getString(R.string.review_news_by, who, n.text)
        NewsKind.DEVICE -> context.getString(R.string.device_added_title) to context.getString(R.string.device_added_news, n.text)
        NewsKind.CODE -> context.getString(R.string.device_code_title) to codeWords(context, name, due)
    }
}

/**
 * The notifications of the team projects that stay connected
 * ([TeamLineService]): that they are, and what comes from the team. Of the news
 * about one thing (a call, a task, a channel) the last stands; tapped, it
 * opens its page.
 */
internal class TeamNotices(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val later = Handler(Looper.getMainLooper())

    init {
        manager?.createNotificationChannels(
            listOf(
                NotificationChannel(STANDING, context.getString(R.string.team_background_channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
                NotificationChannel(HELP, context.getString(R.string.team_background_help_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                    val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
                NotificationChannel(NEWS, context.getString(R.string.team_background_news_channel), NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }

    /** How a project's channel stands: connected, or connected with what was missed before still to be read. */
    enum class Line { ON, READING }

    /** Whether the position goes to the team: the user does not share it, it does, or it should and the phone does not let it. */
    enum class Sharing { OFF, ON, STOPPED }

    /** That the projects [shown] (their names, and how each is connected now, null for not) stay connected; [sharing] the position too. */
    fun standing(shown: List<Pair<String, Line?>>, sharing: Sharing): Notification {
        val lines = shown.map { (name, line) ->
            val says = when (line) {
                Line.ON -> R.string.team_background_on
                Line.READING -> R.string.team_background_reading
                null -> R.string.team_background_off
            }
            context.getString(says, name)
        }
        val more = lines.drop(1) + context.getString(
            when (sharing) {
                Sharing.OFF -> R.string.team_background_text
                Sharing.ON -> R.string.team_background_sharing
                Sharing.STOPPED -> R.string.team_background_not_sharing
            },
        )
        return Notification.Builder(context, STANDING)
            .setSmallIcon(R.drawable.ic_team)
            .setContentTitle(lines.firstOrNull() ?: context.getString(R.string.team_background_channel))
            .setContentText(more.last())
            .setStyle(Notification.BigTextStyle().bigText(more.joinToString("\n")))
            .setOngoing(true)
            .setContentIntent(open(shown.singleOrNull()?.first, TeamLink.Page.MAP, "standing"))
            .apply {
                if (sharing != Sharing.OFF) {
                    val icon = Icon.createWithResource(context, R.drawable.ic_team)
                    addAction(Notification.Action.Builder(icon, context.getString(R.string.tool_stop_sharing_position), TeamLineService.stopSharing(context)).build())
                }
            }
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** Shows, or takes away, what [step] says of project [id], called [project]. */
    fun take(id: String, project: String, step: NewsStep) {
        when (step) {
            is NewsStep.Over -> manager?.cancel("$id/${step.about}", NEWS_ID)
            is NewsStep.Tell -> {
                val tag = "$id/${step.news.about}"
                val rings = step.news.kind.rings
                manager?.notify(tag, NEWS_ID, news(project, step, insistent = rings))
                // A minute of it, no longer, as when the app shows it: then it stands there in silence.
                if (rings) later.postDelayed({ if (standing(tag)) manager?.notify(tag, NEWS_ID, news(project, step, insistent = false)) }, RINGS_MS)
            }
        }
    }

    /** That nothing could reach the user from [from] to [to], in milliseconds of the clock: the phone had ended the app. */
    fun gap(from: Long, to: Long) {
        val far = to - from > 20 * 60 * 60 * 1000L
        val format = if (far) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) else DateFormat.getTimeInstance(DateFormat.SHORT)
        val text = context.getString(R.string.team_background_gap_text)
        val told = Notification.Builder(context, NEWS)
            .setSmallIcon(R.drawable.ic_team)
            .setContentTitle(context.getString(R.string.team_background_gap, format.format(Date(from)), format.format(Date(to))))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open(null, TeamLink.Page.MAP, "gap"))
            .build()
        manager?.notify("gap", NEWS_ID, told)
    }

    /** Takes away all of project [id]'s. */
    fun clear(id: String) {
        manager?.activeNotifications.orEmpty().filter { it.id == NEWS_ID && it.tag.orEmpty().startsWith("$id/") }.forEach { manager?.cancel(it.tag, NEWS_ID) }
    }

    private fun standing(tag: String) = manager?.activeNotifications.orEmpty().any { it.id == NEWS_ID && it.tag == tag }

    private fun news(project: String, step: NewsStep.Tell, insistent: Boolean): Notification {
        val (title, text) = newsWords(context, step.news, step.name)
        val rings = step.news.kind.rings
        return Notification.Builder(context, if (rings) HELP else NEWS)
            .setSmallIcon(R.drawable.ic_team)
            .setSubText(project)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setWhen(step.news.at.toEpochMilli())
            .setShowWhen(true)
            .setCategory(if (rings) Notification.CATEGORY_ALARM else Notification.CATEGORY_MESSAGE)
            // Anyone who picks the phone up may be the one to help; what is written stays behind the lock.
            .setVisibility(if (rings) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(rings && !insistent)
            .setContentIntent(open(project, step.news.kind.page, step.news.about))
            .build()
            .also { if (insistent) it.flags = it.flags or Notification.FLAG_INSISTENT }
    }

    // The app, at [page] of [project]; one intent for each thing, [about], as extras alone do not tell them apart.
    private fun open(project: String?, page: TeamLink.Page, about: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).setAction("team:$about")
        if (project != null) intent.putExtra(EXTRA_TEAM_PROJECT, project).putExtra(EXTRA_TEAM_PAGE, page.name)
        return PendingIntent.getActivity(context, about.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        /** Whether the user turned off the notifications of calls for help alone, in the phone's settings. */
        fun helpMuted(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(HELP)?.importance == NotificationManager.IMPORTANCE_NONE

        private const val STANDING = "team"
        private const val HELP = "team_help"
        private const val NEWS = "team_news"
        private const val NEWS_ID = 9
        private const val RINGS_MS = 60_000L
    }
}

/** The launch intent's extras a team's notification sets: the project it is about, and the page of it to open. */
internal const val EXTRA_TEAM_PROJECT = "org.geocrew.android.TEAM_PROJECT"
internal const val EXTRA_TEAM_PAGE = "org.geocrew.android.TEAM_PAGE"
