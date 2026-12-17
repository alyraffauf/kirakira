package town.aly.kirakira

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import kotlin.system.exitProcess
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small Java-main entry point executed through `app_process` by Enhanced Access.
 *
 * It runs under the privileged shell/root UID, reads the current activity-task list through the
 * hidden IActivityTaskManager binder, and prints a compact JSON snapshot for [SystemTracking].
 * The helper intentionally holds no Android app context and never mutates tasks.
 */
object TaskSnapshotHelper {
    private const val TASK_LIMIT = 100
    const val CLASS_NAME = "town.aly.kirakira.TaskSnapshotHelper"

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            if (args.isNotEmpty()) {
                when (args[0]) {
                    "focus" -> {
                        val taskId =
                            args.getOrNull(1)?.toIntOrNull()
                                ?: throw IllegalArgumentException("Missing task id")
                        val expectedPackage = args.getOrNull(2).orEmpty().trim()
                        focusTask(taskId, expectedPackage)
                        return
                    }
                    else -> throw IllegalArgumentException("Unknown helper command")
                }
            }
            println(snapshotJson())
            System.out.flush()
        } catch (t: Throwable) {
            System.err.println(t.javaClass.simpleName + ": " + t.message)
            System.out.flush()
            exitProcess(1)
        }
    }

    private fun focusTask(taskId: Int, expectedPackage: String) {
        if (!NowPlaying.isValidPackageName(expectedPackage)) {
            throw IllegalArgumentException("Invalid package")
        }
        val service = taskManagerService()
        val target =
            taskList(service).filterNotNull().firstOrNull {
                (field(it, "taskId") as? Number)?.toInt() == taskId
            } ?: throw IllegalStateException("Task not found")
        if ((field(target, "isRunning") as? Boolean) == false) {
            throw IllegalStateException("Task not running")
        }
        if (packageOf(target) != expectedPackage) {
            throw IllegalStateException("Task package mismatch")
        }
        val api = Class.forName("android.app.IActivityTaskManager")
        val method = api.getMethod("setFocusedTask", Integer.TYPE)
        method.invoke(service, taskId)
    }

    private fun packageOf(item: Any): String? {
        val top = componentName(field(item, "topActivity"))
        val base = componentName(field(item, "baseActivity"))
        val intent = field(item, "baseIntent") as? Intent
        return top?.packageName
            ?: base?.packageName
            ?: intent?.component?.packageName
            ?: intent?.`package`
    }

    private fun snapshotJson(): String {
        val service = taskManagerService()
        val tasks = taskList(service)
        val out = JSONArray()
        var complete = tasks.size < TASK_LIMIT
        for (item in tasks) {
            if (item == null) {
                complete = false
                continue
            }
            val running = field(item, "isRunning") as? Boolean
            if (running == false) continue
            val top = componentName(field(item, "topActivity"))
            val base = componentName(field(item, "baseActivity"))
            val intent = field(item, "baseIntent") as? Intent
            val pkg = packageOf(item)
            if (pkg == null || !NowPlaying.isValidPackageName(pkg)) {
                complete = false
                continue
            }
            val obj = JSONObject()
            obj.put("id", intField(item, "taskId", -1))
            obj.put("display", intField(item, "displayId", -1))
            obj.put("visible", boolField(item, "isVisible"))
            obj.put("focused", boolField(item, "isFocused"))
            obj.put("pkg", pkg)
            obj.put("top", top?.flattenToShortString().orEmpty())
            obj.put("base", base?.flattenToShortString().orEmpty())
            obj.put("action", intent?.action.orEmpty().take(256))
            obj.put("data", intent?.dataString.orEmpty().take(4096))
            obj.put("label", taskLabel(item).take(256))
            obj.put("lastActive", longField(item, "lastActiveTime", 0L))
            out.put(obj)
        }
        return JSONObject()
            .put("elapsed", SystemClock.elapsedRealtime())
            .put("complete", complete)
            .put("tasks", out)
            .toString()
    }

    private fun taskManagerService(): Any {
        val activityTaskManager = Class.forName("android.app.ActivityTaskManager")
        val getService = activityTaskManager.getDeclaredMethod("getService")
        getService.isAccessible = true
        return getService.invoke(null)
    }

    private fun taskList(service: Any): List<*> {
        val api = Class.forName("android.app.IActivityTaskManager")
        val result =
            try {
                api.getMethod(
                    "getTasks",
                    Integer.TYPE,
                    java.lang.Boolean.TYPE,
                    java.lang.Boolean.TYPE,
                    Integer.TYPE,
                ).invoke(service, TASK_LIMIT, false, false, -1)
            } catch (_: NoSuchMethodException) {
                api.getMethod(
                    "getTasks",
                    Integer.TYPE,
                    java.lang.Boolean.TYPE,
                    java.lang.Boolean.TYPE,
                ).invoke(service, TASK_LIMIT, false, false)
            }
        @Suppress("UNCHECKED_CAST")
        return result as? List<*> ?: emptyList<Any>()
    }

    private fun field(obj: Any, name: String): Any? {
        var type: Class<*>? = obj.javaClass
        while (type != null) {
            try {
                val f = type.getDeclaredField(name)
                f.isAccessible = true
                return f.get(obj)
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    private fun componentName(value: Any?): ComponentName? = value as? ComponentName

    private fun intField(obj: Any, name: String, fallback: Int): Int =
        (field(obj, name) as? Number)?.toInt() ?: fallback

    private fun longField(obj: Any, name: String, fallback: Long): Long =
        (field(obj, name) as? Number)?.toLong() ?: fallback

    private fun boolField(obj: Any, name: String): Boolean =
        (field(obj, name) as? Boolean) ?: false

    private fun taskLabel(task: Any): String {
        val description = field(task, "taskDescription")
        if (description != null) {
            val label =
                try {
                    description.javaClass.getMethod("getLabel").invoke(description) as? CharSequence
                } catch (_: Throwable) {
                    null
                } ?: try {
                    field(description, "label") as? CharSequence
                } catch (_: Throwable) {
                    null
                }
            if (!label.isNullOrBlank()) return label.toString()
        }
        val fallback = field(task, "description") as? CharSequence
        return fallback?.toString().orEmpty()
    }
}
