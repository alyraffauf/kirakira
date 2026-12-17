package town.aly.kirakira

import android.content.ComponentName
import android.content.Intent
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/**
 * Parses lightweight, text-based PC & game-streaming shortcut files for Moonlight, Artemis, and
 * GameHub without running shell commands or modifying files on disk.
 */
object StreamingShortcuts {
    const val LAUNCHER_ARTEMIS = "%STREAM_ARTEMIS%"
    const val LAUNCHER_MOONLIGHT = "%STREAM_MOONLIGHT%"
    const val LAUNCHER_GAMEHUB = "%PC_GAMEHUB%"

    const val ARTEMIS_PACKAGE = "com.limelight.noir"
    const val MOONLIGHT_PACKAGE = "com.limelight"
    const val SHORTCUT_TRAMPOLINE = "com.limelight.ShortcutTrampoline"

    const val GAMEHUB_PACKAGE = "com.xiaoji.egggame"
    const val GAMEHUB_LITE_PACKAGE = "gamehub.lite"
    const val GAMEHUB_DETAIL_ACTIVITY = "com.xj.landscape.launcher.ui.gamedetail.GameDetailActivity"

    private const val MAX_SHORTCUT_BYTES = 8 * 1024

    data class MoonlightSpec(
        val hostName: String = "",
        val hostUuid: String = "",
        val appName: String = "",
        val appId: String = "",
        val hdr: Boolean = false,
    )

    data class GameHubSpec(
        val steamAppId: Int? = null,
        val gameId: String = "",
        val localGameId: String = "",
        val appName: String = "",
        val gameType: Int = 0,
        val type: Int = 1,
        val autoStart: Boolean = true,
    )

    private fun readTextBounded(file: File): String {
        if (!file.isFile || file.length() !in 1..MAX_SHORTCUT_BYTES) {
            throw IOException("Invalid shortcut file: ${file.name}")
        }
        val text = file.readText().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) throw IOException("Empty shortcut file: ${file.name}")
        return text
    }

    private fun parseKeyValues(text: String): Map<String, String>? {
        if (text.startsWith("{")) {
            return try {
                val obj = JSONObject(text)
                val map = LinkedHashMap<String, String>()
                for (k in obj.keys()) {
                    val v = obj.opt(k)?.toString()?.trim().orEmpty()
                    if (v.isNotEmpty()) map[k.trim().lowercase(Locale.ROOT)] = v
                }
                map
            } catch (_: JSONException) {
                throw IOException("Invalid JSON shortcut")
            }
        }
        val map = LinkedHashMap<String, String>()
        var sawPair = false
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) continue
            val eq = line.indexOf('=')
            val sep = if (eq > 0) eq else line.indexOf(':')
            if (sep <= 0) continue
            val key = line.substring(0, sep).trim().lowercase(Locale.ROOT)
            val value = line.substring(sep + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                map[key] = value
                sawPair = true
            }
        }
        return if (sawPair) map else null
    }

    /**
     * Parse a `.artemis` or `.moonlight` shortcut file.
     * Supports key=value lines, JSON, or single-line `Host|AppName` / `UUID|AppId` shorthand.
     */
    fun parseMoonlight(text: String, fallbackAppName: String = ""): MoonlightSpec {
        val trimmed = text.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) throw IOException("Empty streaming shortcut")
        // Delimiters in a single-line title belong to the title, not to a key-value pair.
        val shorthand =
            !trimmed.startsWith('{') &&
                trimmed.indexOfAny(charArrayOf('|', '=', ':', '\n', '\r')).let { index ->
                    index >= 0 && trimmed[index] == '|' && '\n' !in trimmed && '\r' !in trimmed
                }
        val kv = if (shorthand) null else parseKeyValues(trimmed)
        val spec =
            if (kv != null) {
                MoonlightSpec(
                    hostName = kv["name"] ?: kv["host"] ?: kv["pc"] ?: "",
                    hostUuid = kv["uuid"] ?: kv["hostuuid"] ?: kv["host_uuid"] ?: "",
                    appName = kv["appname"] ?: kv["app_name"] ?: kv["app"] ?: "",
                    appId = kv["appid"] ?: kv["app_id"] ?: kv["id"] ?: "",
                    hdr = parseFlag(kv["hdr"]),
                )
            } else {
                val parts = trimmed.split('|', limit = 2).map { it.trim() }
                val first = parts[0]
                val second = parts.getOrNull(1).orEmpty()
                val firstIsUuid = isValidUuid(first)
                val secondIsId = firstIsUuid && second.toIntOrNull() != null
                MoonlightSpec(
                    hostName = if (firstIsUuid) "" else first,
                    hostUuid = if (firstIsUuid) first else "",
                    appName = if (second.isNotEmpty() && !secondIsId) second else "",
                    appId = if (secondIsId) second else "",
                    hdr = false,
                )
            }
        if (spec.hostUuid.isEmpty() && spec.hostName.isEmpty()) {
            throw IOException("Streaming shortcut needs a host Name or UUID")
        }
        if (spec.hostUuid.isNotEmpty() && !isValidUuid(spec.hostUuid)) {
            throw IOException("Invalid host UUID in streaming shortcut")
        }
        if (spec.appId.isNotEmpty() && spec.appId.toIntOrNull() == null) {
            throw IOException("Invalid numeric AppId in streaming shortcut")
        }
        val resolvedAppName =
            if (spec.appName.isEmpty() && spec.appId.isEmpty()) fallbackAppName.trim()
            else spec.appName
        return spec.copy(appName = resolvedAppName)
    }

    fun buildMoonlightIntent(target: ComponentName, file: File, fallbackTitle: String): Intent {
        val spec = parseMoonlight(readTextBounded(file), fallbackTitle)
        return buildMoonlightIntent(target, spec)
    }

    fun buildMoonlightIntent(target: ComponentName, spec: MoonlightSpec): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            component = target
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (spec.hostUuid.isNotEmpty()) putExtra("UUID", spec.hostUuid)
            if (spec.hostName.isNotEmpty()) putExtra("Name", spec.hostName)
            if (spec.appId.isNotEmpty()) putExtra("AppId", spec.appId)
            if (spec.appName.isNotEmpty()) putExtra("AppName", spec.appName)
            if (spec.hdr) putExtra("HDR", true)
        }

    /**
     * Parse a `.gamehub` shortcut file.
     * Supports a plain numeric Steam App ID (`1145360`) or key=value / JSON fields.
     */
    fun parseGameHub(text: String, fallbackTitle: String = ""): GameHubSpec {
        val trimmed = text.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) throw IOException("Empty GameHub shortcut")
        trimmed.toIntOrNull()?.takeIf { it > 0 }?.let { steamId ->
            return GameHubSpec(
                steamAppId = steamId,
                appName = fallbackTitle.trim(),
                autoStart = true,
            )
        }
        val kv = parseKeyValues(trimmed) ?: throw IOException("Invalid GameHub shortcut")
        val steamRaw = kv["steamappid"] ?: kv["steam_app_id"] ?: kv["appid"]
        val steamId =
            if (steamRaw != null) {
                steamRaw.toIntOrNull()?.takeIf { it > 0 }
                    ?: throw IOException("Invalid steamAppId in GameHub shortcut")
            } else {
                null
            }
        val gameId = kv["id"] ?: kv["gameid"] ?: kv["game_id"] ?: ""
        val localGameId = kv["localgameid"] ?: kv["local_game_id"] ?: ""
        if (steamId == null && gameId.isEmpty() && localGameId.isEmpty()) {
            throw IOException("GameHub shortcut needs steamAppId, id, or localGameId")
        }
        val gameType = kv["gametype"]?.toIntOrNull() ?: kv["game_type"]?.toIntOrNull() ?: 0
        val type = kv["type"]?.toIntOrNull() ?: 1
        val appName =
            kv["localappname"] ?: kv["local_app_name"] ?: kv["name"] ?: fallbackTitle.trim()
        val autoStart = kv["autostartgame"]?.let(::parseFlag) ?: kv["autostart"]?.let(::parseFlag) ?: true
        return GameHubSpec(
            steamAppId = steamId,
            gameId = gameId,
            localGameId = localGameId,
            appName = appName,
            gameType = gameType,
            type = type,
            autoStart = autoStart,
        )
    }

    fun buildGameHubIntent(target: ComponentName, file: File, fallbackTitle: String): Intent {
        val spec = parseGameHub(readTextBounded(file), fallbackTitle)
        return buildGameHubIntent(target, spec)
    }

    const val ACTION_GAMEHUB_LITE_LAUNCH = "gamehub.lite.LAUNCH_GAME"
    const val PKG_GAMEHUB_LITE = "gamehub.lite"

    internal data class GameHubLaunch(
        val action: String,
        val stringExtras: Map<String, String>,
        val intExtras: Map<String, Int>,
        val boolExtras: Map<String, Boolean>,
    )

    internal fun planGameHubLaunch(packageName: String, spec: GameHubSpec): GameHubLaunch {
        val strings = LinkedHashMap<String, String>()
        val ints = LinkedHashMap<String, Int>()
        val bools = LinkedHashMap<String, Boolean>()
        if (packageName == PKG_GAMEHUB_LITE) {
            spec.steamAppId?.let { strings["steamAppId"] = it.toString() }
            if (spec.localGameId.isNotEmpty()) {
                strings["localGameId"] = spec.localGameId
            }
            if (spec.gameId.isNotEmpty()) {
                strings["id"] = spec.gameId
            }
            if (spec.appName.isNotEmpty()) {
                strings["localAppName"] = spec.appName
            }
            bools["autoStartGame"] = spec.autoStart
            return GameHubLaunch(ACTION_GAMEHUB_LITE_LAUNCH, strings, ints, bools)
        }
        bools["autoStartGame"] = spec.autoStart
        ints["gameType"] = spec.gameType
        ints["type"] = spec.type
        spec.steamAppId?.let { ints["steamAppId"] = it }
        if (spec.gameId.isNotEmpty()) {
            strings["id"] = spec.gameId
            strings["localPkg"] = "xj.gamehub.game${spec.gameId}"
        }
        if (spec.localGameId.isNotEmpty()) {
            strings["localGameId"] = spec.localGameId
        }
        if (spec.appName.isNotEmpty()) {
            strings["localAppName"] = spec.appName
        }
        strings["therouter_path"] =
            "/launcher/ui/gamedetail/GameDetailActivity?id=${spec.gameId}&type=${spec.type}&localGameId=${spec.localGameId}"
        return GameHubLaunch(Intent.ACTION_VIEW, strings, ints, bools)
    }

    fun buildGameHubIntent(target: ComponentName, spec: GameHubSpec): Intent {
        val plan = planGameHubLaunch(target.packageName, spec)
        return Intent(plan.action).apply {
            component = target
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            for ((k, v) in plan.stringExtras) putExtra(k, v)
            for ((k, v) in plan.intExtras) putExtra(k, v)
            for ((k, v) in plan.boolExtras) putExtra(k, v)
        }
    }

    private fun isValidUuid(raw: String): Boolean =
        try {
            UUID.fromString(raw)
            true
        } catch (_: IllegalArgumentException) {
            false
        }

    private fun parseFlag(raw: String?): Boolean =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "true",
            "1",
            "yes" -> true
            else -> false
        }
}
