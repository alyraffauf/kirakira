package town.aly.kirakira

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in Enhanced Access transport for handhelds that ship a root `pservice` daemon publishing
 * the `PServerBinder` binder service, including AYN (Thor / Odin) and Retroid Pocket firmware.
 *
 * Transaction code 0 takes a two-element string array `[shellCommand, "0"]` and executes the
 * command as `uid=0`. Its returned stdout is only a single line, so KiraKira follows the same
 * pattern as the stock firmware apps: run a small shell script from app-private storage that
 * writes stdout, stderr, and exit status to files, chowns them back to the launcher UID, and
 * returns.
 *
 * KiraKira only ever sends validated, fixed commands (`ps`, `am force-stop`, helper snapshots)
 * through this transport and never accepts arbitrary shell input from callers.
 */
object BuiltInBridge {
    private const val TAG = "KiraKira-BuiltIn"
    const val SERVICE_NAME = "PServerBinder"
    const val MAX_COMMAND_CHARS = 279
    private const val MAX_OUTPUT_BYTES = 512 * 1024
    private const val STALE_FILE_MS = 10 * 60 * 1000L
    private const val WORKER_THREADS = 2
    private const val QUEUE_CAPACITY = 4
    private val SAFE_ARG = Regex("^[A-Za-z0-9_@%+=:,./-]+$")
    private val VENDOR_SEPARATOR = Regex("[^a-z0-9]+")

    enum class Vendor {
        AYN,
        RETROID,
        GENERIC,
    }

    private val bindLock = Any()
    @Volatile private var boundContext: Context? = null
    @Volatile private var ownerUid: Int = -1
    private val prunePending = AtomicBoolean(false)

    private val commandExecutor =
        ThreadPoolExecutor(
            WORKER_THREADS,
            WORKER_THREADS,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(QUEUE_CAPACITY),
            { runnable ->
                Thread(runnable, "KiraKira-BuiltInCommand").apply { isDaemon = true }
            },
            ThreadPoolExecutor.AbortPolicy(),
        )

    /** Cheap context binding; cacheDir lookup and disk work are deferred to the command worker. */
    fun bind(context: Context) {
        val appContext = context.applicationContext ?: context
        val uid = Process.myUid()
        synchronized(bindLock) {
            if (boundContext !== appContext || ownerUid != uid) prunePending.set(true)
            boundContext = appContext
            ownerUid = uid
        }
    }

    internal fun vendorFor(
        manufacturer: String?,
        model: String?,
        brand: String?,
    ): Vendor {
        val tokens = HashSet<String>()
        fun addIdentity(value: String?) {
            if (value.isNullOrBlank()) return
            for (token in value.lowercase(Locale.ROOT).split(VENDOR_SEPARATOR)) {
                if (token.isNotEmpty()) tokens.add(token)
            }
        }
        addIdentity(manufacturer)
        addIdentity(model)
        addIdentity(brand)
        return when {
            "retroid" in tokens -> Vendor.RETROID
            "ayn" in tokens -> Vendor.AYN
            else -> Vendor.GENERIC
        }
    }

    fun currentVendor(): Vendor =
        try {
            vendorFor(Build.MANUFACTURER, Build.MODEL, Build.BRAND)
        } catch (_: Throwable) {
            Vendor.GENERIC
        }

    private fun resolveStorage(): Pair<File, Int>? {
        val appContext = boundContext ?: return null
        val uid = ownerUid
        if (uid < 0) return null
        val cacheDir = appContext.cacheDir
        var dir: File? = null
        for (name in arrayOf("builtin-access", "builtin-access-2", "builtin-access-3")) {
            val candidate = File(cacheDir, name)
            if (!candidate.isDirectory && !candidate.mkdirs() && !candidate.isDirectory) continue
            if (!candidate.canWrite()) continue
            dir = candidate
            break
        }
        val resolved = dir ?: return null
        if (prunePending.compareAndSet(true, false)) {
            pruneStaleFiles(resolved)
            pruneLegacyDirectories(cacheDir)
        }
        return resolved to uid
    }

    private fun pruneLegacyDirectories(cacheDir: File) {
        for (name in arrayOf("ayn-access", "ayn-access-2", "ayn-access-3")) {
            try {
                val legacy = File(cacheDir, name)
                if (legacy.exists()) legacy.deleteRecursively()
            } catch (_: Throwable) {}
        }
    }

    private fun pruneStaleFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - STALE_FILE_MS
        val files = try {
            dir.listFiles()
        } catch (_: Throwable) {
            null
        } ?: return
        for (file in files) {
            try {
                if (file.isFile && file.lastModified() < cutoff) file.delete()
            } catch (_: Throwable) {}
        }
    }

    fun serviceBinder(): IBinder? =
        try {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val checkService = serviceManager.getMethod("checkService", String::class.java)
            val binder = checkService.invoke(null, SERVICE_NAME) as? IBinder
            if (binder != null && binder.isBinderAlive) binder else null
        } catch (_: Throwable) {
            null
        }

    fun isAvailable(): Boolean = serviceBinder() != null

    internal fun shellQuote(arg: String): String =
        if (arg.isNotEmpty() && SAFE_ARG.matches(arg)) {
            arg
        } else {
            "'" + arg.replace("'", "'\\''") + "'"
        }

    internal fun buildInvocation(cmd: Array<String>, timeoutMs: Long): String? {
        if (cmd.isEmpty()) return null
        val timeoutSeconds = ((timeoutMs + 999L) / 1000L).coerceIn(1L, 15L)
        val quoted = cmd.joinToString(" ") { shellQuote(it) }
        return "/system/bin/timeout $timeoutSeconds $quoted"
    }

    internal fun buildScript(
        invocation: String,
        outPath: String,
        errPath: String,
        rcPath: String,
        uid: Int,
    ): String {
        val out = shellQuote(outPath)
        val err = shellQuote(errPath)
        val rc = shellQuote(rcPath)
        return buildString {
            append("#!/system/bin/sh\n")
            append("umask 077\n")
            append(invocation).append(" >").append(out).append(" 2>").append(err).append('\n')
            append("builtin_rc=$?\n")
            append("printf '%s\\n' \"\$builtin_rc\" > ").append(rc).append('\n')
            append("/system/bin/chown ").append(uid).append(' ')
                .append(out).append(' ').append(err).append(' ').append(rc).append('\n')
            append("/system/bin/chmod 600 ")
                .append(out).append(' ').append(err).append(' ').append(rc).append('\n')
        }
    }

    fun runCommand(
        cmd: Array<String>,
        timeoutMs: Long = 3500L,
    ): ShizukuBridge.CommandResult? {
        val invocation = buildInvocation(cmd, timeoutMs) ?: return null
        val boundedMs = timeoutMs.coerceIn(100L, 10_000L)
        val cancelled = AtomicBoolean(false)
        val task =
            Callable<ShizukuBridge.CommandResult?> {
                var script: File? = null
                var out: File? = null
                var err: File? = null
                var rc: File? = null
                try {
                    if (cancelled.get()) return@Callable null
                    val binder = serviceBinder()
                    if (binder == null) {
                        Log.w(TAG, "PServerBinder unavailable")
                        return@Callable null
                    }
                    if (cancelled.get()) return@Callable null
                    val storage = resolveStorage()
                    if (storage == null) {
                        Log.w(TAG, "Built-in storage unavailable")
                        return@Callable null
                    }
                    val dir = storage.first
                    val uid = storage.second
                    if (cancelled.get()) return@Callable null
                    val token = UUID.randomUUID().toString().replace("-", "")
                    script = File(dir, "s-$token.sh")
                    out = File(dir, "o-$token")
                    err = File(dir, "e-$token")
                    rc = File(dir, "r-$token")
                    script.writeText(
                        buildScript(
                            invocation = invocation,
                            outPath = out.absolutePath,
                            errPath = err.absolutePath,
                            rcPath = rc.absolutePath,
                            uid = uid,
                        ),
                        StandardCharsets.UTF_8,
                    )
                    val vendorCommand = "/system/bin/sh ${script.absolutePath}"
                    if (vendorCommand.length > MAX_COMMAND_CHARS) {
                        Log.w(TAG, "Built-in command path too long: ${vendorCommand.length}")
                        return@Callable null
                    }
                    if (cancelled.get()) return@Callable null
                    if (!transact(binder, vendorCommand)) {
                        Log.w(TAG, "PServerBinder rejected command")
                        return@Callable null
                    }
                    if (cancelled.get()) return@Callable null
                    if (!rc.isFile) {
                        Log.w(TAG, "Built-in exit status missing")
                        return@Callable null
                    }
                    val exitCode =
                        rc.readText(StandardCharsets.UTF_8).trim().toIntOrNull()
                            ?: return@Callable null
                    if (exitCode !in 0..255) return@Callable null
                    val outRead = readLimited(out)
                    val errRead = readLimited(err)
                    ShizukuBridge.CommandResult(
                        exitCode = exitCode,
                        stdout = outRead.text,
                        stderr = errRead.text,
                        truncated = outRead.truncated || errRead.truncated,
                        incomplete = false,
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "Built-in command failed", t)
                    null
                } finally {
                    cleanupFiles(script, out, err, rc)
                }
            }
        val future =
            try {
                commandExecutor.submit(task)
            } catch (_: RejectedExecutionException) {
                return null
            }
        return try {
            future.get(boundedMs + 1200L, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            cancelled.set(true)
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            cancelled.set(true)
            null
        } catch (_: ExecutionException) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun cleanupFiles(vararg files: File?) {
        for (file in files) {
            if (file == null) continue
            try {
                file.delete()
            } catch (_: Throwable) {}
        }
    }

    private fun transact(binder: IBinder, command: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeStringArray(arrayOf(command, "0"))
            if (!binder.transact(0, data, reply, 0)) return false
            reply.setDataPosition(0)
            reply.createByteArray()
            true
        } catch (_: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private data class LimitedText(val text: String, val truncated: Boolean)

    private fun readLimited(file: File): LimitedText {
        if (!file.isFile) return LimitedText("", truncated = false)
        FileInputStream(file).use { input ->
            val buffer =
                ByteArray(minOf(file.length(), MAX_OUTPUT_BYTES.toLong()).toInt().coerceAtLeast(0))
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            val truncated = file.length() > MAX_OUTPUT_BYTES.toLong() || input.read() >= 0
            return LimitedText(
                text = String(buffer, 0, offset, StandardCharsets.UTF_8),
                truncated = truncated,
            )
        }
    }
}
