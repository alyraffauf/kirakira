package town.aly.kirakira

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Process
import android.os.UserHandle

/** Main-thread notifications stay queued while Home is stopped or a scan is in progress. */
internal class LibraryChanges {
    private val packages = linkedSetOf<String>()
    var needsScan = false
        private set

    fun packagesChanged(names: Collection<String>) {
        if (SystemCatalog.ES_DE_PACKAGE in names) needsScan = true
        packages.addAll(names)
    }

    fun storageChanged() {
        needsScan = true
    }

    fun drain(): Set<String> {
        needsScan = false
        return packages.toSet().also { packages.clear() }
    }
}

internal class LibraryObserver(
    private val main: Handler,
    private val changes: LibraryChanges,
    private val refresh: Runnable,
) : LauncherApps.Callback() {
    private val media = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            changes.storageChanged()
            schedule()
        }
    }

    fun register(context: Context) {
        context.getSystemService(LauncherApps::class.java).registerCallback(this, main)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        context.registerReceiver(media, filter, Context.RECEIVER_NOT_EXPORTED)
    }

    fun unregister(context: Context) {
        context.getSystemService(LauncherApps::class.java).unregisterCallback(this)
        context.unregisterReceiver(media)
        main.removeCallbacks(refresh)
    }

    private fun schedule() {
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, 300L)
    }

    private fun changed(user: UserHandle, names: Array<out String>) {
        if (user != Process.myUserHandle() || names.isEmpty()) return
        changes.packagesChanged(names.asList())
        schedule()
    }

    override fun onPackageAdded(name: String, user: UserHandle) = changed(user, arrayOf(name))
    override fun onPackageRemoved(name: String, user: UserHandle) = changed(user, arrayOf(name))
    override fun onPackageChanged(name: String, user: UserHandle) = changed(user, arrayOf(name))
    override fun onPackagesAvailable(names: Array<String>, user: UserHandle, replacing: Boolean) =
        changed(user, names)
    override fun onPackagesUnavailable(names: Array<String>, user: UserHandle, replacing: Boolean) =
        changed(user, names)
}
