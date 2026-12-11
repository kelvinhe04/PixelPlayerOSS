package com.lostf1sh.pixelplayeross.utils

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.lostf1sh.pixelplayeross.data.service.MusicService

/**
 * EXPERIMENT (fork build): some phones' vendor "cleaner" force-stops the app while it plays in
 * the background. The system restarts the process a second later, so this checks the last exit
 * reason and, when it was a system force stop during playback, starts the service to resume.
 * It never resumes after a user action (Settings force stop, swipe from Recents, pause, close).
 */
object ResumeAfterKill {
    private const val PREFS = "resume_after_kill"
    private const val MAX_AGE_MS = 30_000L
    private const val TASK_REMOVED_WINDOW_MS = 15_000L
    private const val MIN_GAP_BETWEEN_RESUMES_MS = 120_000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setWasPlaying(context: Context, playing: Boolean) {
        prefs(context).edit().putBoolean("was_playing", playing).apply()
    }

    /** Called about once a second while playing, so a force stop loses at most ~1 s of position. */
    fun savePosition(context: Context, mediaId: String?, positionMs: Long) {
        prefs(context).edit().putString("pos_media_id", mediaId).putLong("pos_ms", positionMs).apply()
    }

    fun savedMediaId(context: Context): String? = prefs(context).getString("pos_media_id", null)

    fun savedPositionMs(context: Context): Long = prefs(context).getLong("pos_ms", 0L)

    fun markTaskRemoved(context: Context) {
        prefs(context).edit().putLong("task_removed_at", System.currentTimeMillis()).commit()
    }

    fun maybeResume(app: Application) {
        runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = am.getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull() ?: return
            val p = prefs(app)
            val now = System.currentTimeMillis()

            if (info.reason != ApplicationExitInfo.REASON_USER_REQUESTED) return
            if (info.description?.contains("(system)") != true) return
            if (now - info.timestamp > MAX_AGE_MS) return
            if (p.getLong("handled_ts", 0L) == info.timestamp) return
            p.edit().putLong("handled_ts", info.timestamp).apply()

            if (!p.getBoolean("was_playing", false)) {
                BreadcrumbLog.log("resume-after-kill: skipped (was not playing)")
                return
            }
            val removedAt = p.getLong("task_removed_at", 0L)
            if (info.timestamp - removedAt in 0..TASK_REMOVED_WINDOW_MS) {
                BreadcrumbLog.log("resume-after-kill: skipped (user swiped the app away)")
                return
            }
            if (now - p.getLong("last_resume_at", 0L) < MIN_GAP_BETWEEN_RESUMES_MS) {
                BreadcrumbLog.log("resume-after-kill: skipped (resumed too recently)")
                return
            }
            p.edit().putLong("last_resume_at", now).apply()

            BreadcrumbLog.log("resume-after-kill: system force stop during playback, resuming")
            val intent = Intent().apply {
                component = ComponentName(app, MusicService::class.java)
                action = MusicService.ACTION_RESUME_AFTER_KILL
                putExtra(MusicService.EXTRA_FORCE_FOREGROUND_ON_START, true)
            }
            MusicService.markPendingTemporaryForegroundStart()
            try {
                app.startForegroundService(intent)
            } catch (t: Throwable) {
                MusicService.unmarkPendingTemporaryForegroundStart()
                BreadcrumbLog.log("resume-after-kill: start denied: ${t.javaClass.simpleName}")
            }
        }
    }
}
