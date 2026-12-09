package com.lostf1sh.pixelplayeross.utils

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostic breadcrumb log, written line by line (and closed every time) to
 * Android/data/<package>/files/breadcrumbs.txt so it survives the process being killed.
 * Used to find out what the app was doing right before the system force-stops it.
 */
object BreadcrumbLog {
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun init(app: Application) {
        val dir = app.getExternalFilesDir(null) ?: return
        val current = File(dir, "breadcrumbs.txt")
        if (current.length() > 600_000) current.renameTo(File(dir, "breadcrumbs.old.txt"))
        file = File(dir, "breadcrumbs.txt")
        log("==== process start pid=${Process.myPid()} sdk=${android.os.Build.VERSION.SDK_INT}")
        logHistoricalExits(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, s: Bundle?) = log("activity created ${a.javaClass.simpleName}")
            override fun onActivityStarted(a: Activity) = log("activity started ${a.javaClass.simpleName}")
            override fun onActivityResumed(a: Activity) = log("activity resumed ${a.javaClass.simpleName}")
            override fun onActivityPaused(a: Activity) = log("activity paused ${a.javaClass.simpleName}")
            override fun onActivityStopped(a: Activity) = log("activity stopped ${a.javaClass.simpleName}")
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
            override fun onActivityDestroyed(a: Activity) = log("activity destroyed ${a.javaClass.simpleName} finishing=${a.isFinishing}")
        })
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = log("trimMemory level=$level")
            override fun onConfigurationChanged(newConfig: Configuration) {}
            override fun onLowMemory() = log("LOW MEMORY")
        })
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            log("UNCAUGHT on ${t.name}: ${android.util.Log.getStackTraceString(e)}")
            prev?.uncaughtException(t, e)
        }
        Thread({
            while (true) {
                try {
                    Thread.sleep(15_000)
                    heartbeat(app)
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Throwable) {
                }
            }
        }, "breadcrumb-heartbeat").apply { isDaemon = true }.start()
    }

    private fun heartbeat(app: Application) {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        val rt = Runtime.getRuntime()
        val fds = File("/proc/self/fd").list()?.size ?: -1
        log(
            "hb importance=${info.importance} javaUsedMb=${(rt.totalMemory() - rt.freeMemory()) shr 20} " +
                "nativeMb=${Debug.getNativeHeapAllocatedSize() shr 20} threads=${Thread.getAllStackTraces().size} " +
                "fds=$fds cpuMs=${Process.getElapsedCpuTime()} up=${SystemClock.elapsedRealtime() / 1000}s"
        )
    }

    private fun logHistoricalExits(app: Application) {
        runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(app.packageName, 0, 4).forEach {
                log("prev exit: ts=${fmt.format(Date(it.timestamp))} reason=${it.reason} desc=${it.description} importance=${it.importance} pss=${it.pss}")
            }
        }
    }

    @Synchronized
    fun log(msg: String) {
        val f = file ?: return
        runCatching { FileWriter(f, true).use { it.write("${fmt.format(Date())} $msg\n") } }
    }
}
