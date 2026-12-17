package town.aly.kirakira

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import moe.shizuku.api.BinderContainer

/**
 * Receives the privileged Shizuku service binder pushed by Shizuku server on app start.
 * Protected in AndroidManifest.xml by INTERACT_ACROSS_USERS_FULL so only shell/root can call it.
 */
class ShizukuProvider : ContentProvider() {
    override fun attachInfo(context: android.content.Context?, info: ProviderInfo?) {
        super.attachInfo(context, info)
    }

    override fun onCreate(): Boolean {
        val appContext = context
        val pkg = appContext?.packageName
        if (appContext != null) {
            try {
                BuiltInBridge.bind(appContext)
            } catch (_: Throwable) {}
        }
        if (!pkg.isNullOrEmpty()) {
            ShizukuBridge.tryInitSui(pkg)
        }
        return true
    }

    @Suppress("DEPRECATION")
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (ShizukuBridge.isSui()) return Bundle()
        if (extras == null) return null
        extras.classLoader = BinderContainer::class.java.classLoader
        val reply = Bundle()
        when (method) {
            METHOD_SEND_BINDER -> {
                if (!ShizukuBridge.pingBinder()) {
                    val container =
                        if (Build.VERSION.SDK_INT >= 33) {
                            extras.getParcelable(EXTRA_BINDER, BinderContainer::class.java)
                        } else {
                            extras.getParcelable(EXTRA_BINDER)
                        }
                    val binder = container?.binder
                    val pkg = context?.packageName
                    if (binder != null && !pkg.isNullOrEmpty()) {
                        ShizukuBridge.onBinderReceived(binder, pkg)
                    }
                }
            }
            METHOD_GET_BINDER -> {
                val binder = ShizukuBridge.currentBinder()
                if (binder == null || !binder.pingBinder()) return null
                reply.putParcelable(EXTRA_BINDER, BinderContainer(binder))
            }
            else -> return null
        }
        return reply
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val METHOD_SEND_BINDER = "sendBinder"
        const val METHOD_GET_BINDER = "getBinder"
        const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
    }
}
