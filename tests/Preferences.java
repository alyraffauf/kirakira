package town.aly.luma;

import android.content.SharedPreferences;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/** Only the preference operations used by the launcher in host tests. */
final class Preferences {
    static SharedPreferences create() {
        Map<String, Object> data = new HashMap<>();
        Class<?>[] interfaces = {SharedPreferences.class, SharedPreferences.Editor.class};
        return (SharedPreferences)
                Proxy.newProxyInstance(
                        Preferences.class.getClassLoader(),
                        interfaces,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getString", "getBoolean", "getLong" ->
                                            data.getOrDefault(args[0], args[1]);
                                    case "putString", "putBoolean", "putLong" -> {
                                        data.put((String) args[0], args[1]);
                                        yield proxy;
                                    }
                                    case "edit" -> proxy;
                                    case "apply" -> null;
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }
}
