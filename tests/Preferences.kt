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
                "contains" -> data.containsKey(args[0] as String)
                "getAll" -> LinkedHashMap(data)
                "getString",
                "getBoolean",
                "getInt",
                "getLong",
                "getFloat" -> data.getOrDefault(args[0] as String, args[1])
                "putString",
                "putBoolean",
                "putInt",
                "putLong",
                "putFloat" -> {
                    data[args[0] as String] = args[1]
                    proxy
                }
                "remove" -> {
                    data.remove(args[0] as String)
                    proxy
                }
                "edit" -> proxy
                "apply" -> null
                else -> throw UnsupportedOperationException(method.name)
            }
        } as SharedPreferences
    }
}
