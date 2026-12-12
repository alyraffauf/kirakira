package town.aly.kirakira

import android.content.SharedPreferences
import java.lang.reflect.Proxy

/** Only the preference operations used by the launcher in host tests. */
object Preferences {
    fun create(): SharedPreferences {
        val data = mutableMapOf<String, Any?>()
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getString",
                "getBoolean",
                "getLong" -> data.getOrDefault(args[0] as String, args[1])
                "putString",
                "putBoolean",
                "putLong" -> {
                    data[args[0] as String] = args[1]
                    proxy
                }
                "edit" -> proxy
                "apply" -> null
                else -> throw UnsupportedOperationException(method.name)
            }
        } as SharedPreferences
    }
}
