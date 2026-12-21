package town.aly.kirakira

import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-dependency client for Shizuku / Sui (wire-compatible with Shizuku API v11–v13+).
 * Provides optional Enhanced Access for user-scoped Quick-Kill and running-process liveness checks.
 */
object ShizukuBridge {
    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"
    private const val TAG = "KiraKira-Shizuku"

    private const val SERVICE_DESCRIPTOR = "moe.shizuku.server.IShizukuService"
    private const val APP_DESCRIPTOR = "moe.shizuku.server.IShizukuApplication"
    private const val PROCESS_DESCRIPTOR = "moe.shizuku.server.IRemoteProcess"

    // AIDL transaction codes: FIRST_CALL_TRANSACTION (1) + explicit offset.
    private const val TX_SERVICE_GET_VERSION = IBinder.FIRST_CALL_TRANSACTION + 2
    private const val TX_SERVICE_GET_UID = IBinder.FIRST_CALL_TRANSACTION + 3
    private const val TX_SERVICE_NEW_PROCESS = IBinder.FIRST_CALL_TRANSACTION + 7
    private const val TX_SERVICE_REQUEST_PERMISSION = IBinder.FIRST_CALL_TRANSACTION + 14
    private const val TX_SERVICE_CHECK_SELF_PERMISSION = IBinder.FIRST_CALL_TRANSACTION + 15
    private const val TX_SERVICE_ATTACH_V11 = 14
    private const val TX_SERVICE_ATTACH_V13 = IBinder.FIRST_CALL_TRANSACTION + 17

    private const val TX_APP_BIND_APPLICATION = IBinder.FIRST_CALL_TRANSACTION + 1
    private const val TX_APP_DISPATCH_PERMISSION = IBinder.FIRST_CALL_TRANSACTION + 2

    private const val TX_PROC_GET_INPUT = IBinder.FIRST_CALL_TRANSACTION + 1
    private const val TX_PROC_GET_ERROR = IBinder.FIRST_CALL_TRANSACTION + 2
    private const val TX_PROC_EXIT_VALUE = IBinder.FIRST_CALL_TRANSACTION + 4
    private const val TX_PROC_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 5
    private const val TX_PROC_ALIVE = IBinder.FIRST_CALL_TRANSACTION + 6
    private const val TX_PROC_WAIT_FOR_TIMEOUT = IBinder.FIRST_CALL_TRANSACTION + 7

    private const val SERVER_VERSION = 13
    private const val ATTACH_PACKAGE_NAME = "shizuku:attach-package-name"
    private const val ATTACH_API_VERSION = "shizuku:attach-api-version"
    private const val BIND_SERVER_VERSION = "shizuku:attach-reply-version"
    private const val BIND_SERVER_UID = "shizuku:attach-reply-uid"
    private const val BIND_PERMISSION_GRANTED = "shizuku:attach-reply-permission-granted"
    private const val REQUEST_PERMISSION_ALLOWED = "shizuku:request-permission-reply-allowed"

    private const val SUI_TRANSACTION_CODE = 0x5F535549 // '_SUI'
    private const val SUI_DESCRIPTOR = "android.app.IActivityManager"
    private const val SUI_ACTION_GET_BINDER = 2

    private const val PERMISSION_REQUEST_CODE = 4201
    private const val MAX_OUTPUT_BYTES = 512 * 1024
    private const val PER_USER_RANGE = 100_000

    enum class Status {
        NOT_INSTALLED,
        NOT_RUNNING,
        PERMISSION_REQUIRED,
        READY,
    }

    /** Which local transport currently backs Enhanced Access. */
    enum class Provider {
        NONE,
        SHIZUKU,
        AYN,
        RETROID,
        BUILT_IN,
    }

    data class CommandResult(
        val exitCode: Int,
        val stdout: String = "",
        val stderr: String = "",
        val truncated: Boolean = false,
        val incomplete: Boolean = false,
    ) {
        val succeeded: Boolean
            get() = exitCode == 0 && !incomplete
    }

    data class QuitResult(
        val stoppedGame: Boolean,
        val stoppedCompanions: Int,
        val failedPackages: List<String>,
        val usedEnhancedAccess: Boolean,
    )

    interface Backend {
        fun isReady(): Boolean
        fun runCommand(cmd: Array<String>, timeoutMs: Long = 3500L): CommandResult?
    }

    private data class ReadResult(
        val text: String,
        val truncated: Boolean,
        val ioError: Boolean,
    )

    private val lock = Any()
    @Volatile private var binder: IBinder? = null
    @Volatile private var serverUid: Int = -1
    @Volatile private var serverVersion: Int = -1
    @Volatile private var permissionGranted: Boolean = false
    @Volatile private var preV11: Boolean = false
    @Volatile private var suiMode: Boolean = false
    @Volatile private var binderReady: Boolean = false
    @Volatile private var cachedInstalled: Boolean = false
    @Volatile private var builtInProviderValue: Provider = Provider.NONE
    @Volatile private var activeProviderValue: Provider = Provider.NONE
    @Volatile private var cachedStatusValue: Status = Status.NOT_INSTALLED

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private val deathRecipient = IBinder.DeathRecipient {
        synchronized(lock) {
            binder = null
            binderReady = false
            permissionGranted = false
            serverUid = -1
            serverVersion = -1
            preV11 = false
            updateCachedStatusLocked()
        }
        notifyListeners()
    }

    private val appBinder: Binder by lazy {
        object : Binder() {
            override fun onTransact(
                code: Int,
                data: Parcel,
                reply: Parcel?,
                flags: Int,
            ): Boolean {
                when (code) {
                    INTERFACE_TRANSACTION -> {
                        reply?.writeString(APP_DESCRIPTOR)
                        return true
                    }
                    TX_APP_BIND_APPLICATION -> {
                        data.enforceInterface(APP_DESCRIPTOR)
                        val bundle =
                            if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data) else null
                        if (bundle != null) {
                            synchronized(lock) {
                                serverUid = bundle.getInt(BIND_SERVER_UID, -1)
                                serverVersion = bundle.getInt(BIND_SERVER_VERSION, -1)
                                permissionGranted = bundle.getBoolean(BIND_PERMISSION_GRANTED, false)
                                binderReady = true
                                updateCachedStatusLocked()
                            }
                            notifyListeners()
                        }
                        return true
                    }
                    TX_APP_DISPATCH_PERMISSION -> {
                        data.enforceInterface(APP_DESCRIPTOR)
                        data.readInt() // requestCode
                        val bundle =
                            if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data) else null
                        if (bundle != null) {
                            val allowed = bundle.getBoolean(REQUEST_PERMISSION_ALLOWED, false)
                            synchronized(lock) {
                                permissionGranted = allowed
                                updateCachedStatusLocked()
                            }
                            notifyListeners()
                        }
                        return true
                    }
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
    }

    private fun updateCachedStatusLocked() {
        val shizukuStatus =
            when {
                binder != null -> if (permissionGranted) Status.READY else Status.PERMISSION_REQUIRED
                cachedInstalled || suiMode -> Status.NOT_RUNNING
                else -> Status.NOT_INSTALLED
            }
        val shizukuReady = binder != null && permissionGranted
        val builtIn = builtInProviderValue
        activeProviderValue =
            when {
                shizukuReady -> Provider.SHIZUKU
                builtIn != Provider.NONE -> builtIn
                else -> Provider.NONE
            }
        cachedStatusValue = if (builtIn != Provider.NONE) Status.READY else shizukuStatus
    }

    internal fun providerForVendor(vendor: BuiltInBridge.Vendor): Provider =
        when (vendor) {
            BuiltInBridge.Vendor.AYN -> Provider.AYN
            BuiltInBridge.Vendor.RETROID -> Provider.RETROID
            BuiltInBridge.Vendor.GENERIC -> Provider.BUILT_IN
        }

    private fun resolveBuiltInProvider(): Provider =
        if (BuiltInBridge.isAvailable()) providerForVendor(BuiltInBridge.currentVendor())
        else Provider.NONE

    /** Current Android user ID for this launcher process (0 for primary user). */
    fun currentUserId(): Int =
        try {
            (Process.myUid() / PER_USER_RANGE).coerceAtLeast(0)
        } catch (_: Throwable) {
            0
        }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        val run = Runnable {
            for (listener in listeners) {
                try {
                    listener()
                } catch (_: Throwable) {}
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run.run()
        } else {
            mainHandler.post(run)
        }
    }

    fun isSui(): Boolean = suiMode

    fun currentBinder(): IBinder? = binder

    fun pingBinder(): Boolean {
        val current = binder ?: return false
        return try {
            current.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun serverUid(): Int = serverUid

    fun isRootServer(): Boolean = serverUid == 0

    /** Non-blocking status snapshot safe to call from `onDraw()` and UI callbacks. */
    fun cachedStatus(): Status = cachedStatusValue

    /** Non-blocking readiness snapshot safe for UI rendering and fast-path checks. */
    fun isReadyCached(): Boolean = cachedStatusValue == Status.READY

    fun activeProvider(): Provider = activeProviderValue

    /** Refresh installed/binder/permission status asynchronously without blocking the UI thread. */
    fun refreshStatusAsync(
        context: Context,
        executor: Executor,
        onComplete: (() -> Unit)? = null,
    ) {
        val appContext = context.applicationContext ?: context
        try {
            executor.execute {
                try {
                    BuiltInBridge.bind(appContext)
                } catch (_: Throwable) {}
                if (!pingBinder()) {
                    tryInitSui(appContext.packageName)
                }
                val before = cachedStatusValue
                val beforeProvider = activeProviderValue
                val installed = isShizukuInstalled(appContext)
                val alive = pingBinder()
                val granted = if (alive) hasPermission() else false
                val builtIn = resolveBuiltInProvider()
                val next =
                    synchronized(lock) {
                        cachedInstalled = installed
                        builtInProviderValue = builtIn
                        if (!alive && binder != null) {
                            binder = null
                            binderReady = false
                            permissionGranted = false
                            serverUid = -1
                            serverVersion = -1
                            preV11 = false
                        } else if (alive) {
                            permissionGranted = granted
                        }
                        updateCachedStatusLocked()
                        cachedStatusValue
                    }
                if (activeProviderValue != beforeProvider) {
                    Log.i(TAG, "Enhanced access provider: ${activeProviderValue}")
                }
                if (next != before || activeProviderValue != beforeProvider) {
                    notifyListeners()
                }
                if (onComplete != null) {
                    mainHandler.post {
                        try {
                            onComplete()
                        } catch (_: Throwable) {}
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    fun tryInitSui(packageName: String): Boolean {
        if (suiMode && pingBinder()) return true
        val received =
            try {
                val sm = Class.forName("android.os.ServiceManager")
                val getService = sm.getMethod("getService", String::class.java)
                val amBinder = getService.invoke(null, "activity") as? IBinder ?: return false
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(SUI_DESCRIPTOR)
                    data.writeInt(SUI_ACTION_GET_BINDER)
                    amBinder.transact(SUI_TRANSACTION_CODE, data, reply, 0)
                    reply.readException()
                    reply.readStrongBinder()
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            } catch (_: Throwable) {
                null
            }
        if (received != null) {
            suiMode = true
            onBinderReceived(received, packageName)
            return true
        }
        return false
    }

    fun onBinderReceived(newBinder: IBinder?, packageName: String) {
        val changed =
            synchronized(lock) {
                if (binder === newBinder) return
                val previous = binder
                if (previous != null) {
                    try {
                        previous.unlinkToDeath(deathRecipient, 0)
                    } catch (_: Throwable) {}
                }
                binder = newBinder
                binderReady = false
                permissionGranted = false
                serverUid = -1
                serverVersion = -1
                preV11 = false
                updateCachedStatusLocked()
                true
            }
        if (!changed) return
        if (newBinder == null) {
            notifyListeners()
            return
        }
        try {
            newBinder.linkToDeath(deathRecipient, 0)
        } catch (_: Throwable) {}
        val attached =
            try {
                attachApplicationV13(newBinder, packageName) ||
                    attachApplicationV11(newBinder, packageName)
            } catch (e: Throwable) {
                Log.w(TAG, "Shizuku attachApplication failed", e)
                false
            }
        if (!attached) {
            synchronized(lock) {
                preV11 = true
                binderReady = true
            }
        }
        refreshMetadataLocked(newBinder)
        notifyListeners()
    }

    private fun attachApplicationV13(target: IBinder, packageName: String): Boolean {
        val args =
            Bundle().apply {
                putInt(ATTACH_API_VERSION, SERVER_VERSION)
                putString(ATTACH_PACKAGE_NAME, packageName)
            }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR)
            data.writeStrongBinder(appBinder)
            data.writeInt(1)
            args.writeToParcel(data, 0)
            val ok = target.transact(TX_SERVICE_ATTACH_V13, data, reply, 0)
            if (ok) reply.readException()
            ok
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun attachApplicationV11(target: IBinder, packageName: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR)
            data.writeStrongBinder(appBinder)
            data.writeString(packageName)
            val ok = target.transact(TX_SERVICE_ATTACH_V11, data, reply, 0)
            if (ok) reply.readException()
            ok
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun refreshMetadataLocked(target: IBinder) {
        val uid = queryInt(target, TX_SERVICE_GET_UID)
        val ver = queryInt(target, TX_SERVICE_GET_VERSION)
        val granted = querySelfPermission(target)
        synchronized(lock) {
            if (binder !== target) return
            if (uid >= 0) serverUid = uid
            if (ver >= 0) serverVersion = ver
            if (granted != null) permissionGranted = granted
            binderReady = true
            updateCachedStatusLocked()
        }
    }

    private fun queryInt(target: IBinder, code: Int): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR)
            if (!target.transact(code, data, reply, 0)) return -1
            reply.readException()
            reply.readInt()
        } catch (_: Throwable) {
            -1
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun querySelfPermission(target: IBinder): Boolean? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR)
            if (!target.transact(TX_SERVICE_CHECK_SELF_PERMISSION, data, reply, 0)) return null
            reply.readException()
            reply.readInt() != 0
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    fun isShizukuInstalled(context: Context): Boolean =
        try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }

    fun hasPermission(): Boolean {
        val current = binder ?: return false
        if (!pingBinder()) return false
        if (permissionGranted) return true
        val live = querySelfPermission(current) ?: return false
        if (live) {
            synchronized(lock) {
                permissionGranted = true
                updateCachedStatusLocked()
            }
        }
        return live
    }

    fun status(context: Context): Status {
        try {
            BuiltInBridge.bind(context)
        } catch (_: Throwable) {}
        val installed = isShizukuInstalled(context)
        val alive = pingBinder()
        val granted = if (alive) hasPermission() else false
        val builtIn = resolveBuiltInProvider()
        return synchronized(lock) {
            cachedInstalled = installed
            builtInProviderValue = builtIn
            if (alive) permissionGranted = granted
            updateCachedStatusLocked()
            cachedStatusValue
        }
    }

    fun statusLabel(status: Status): String =
        statusLabel(status, activeProviderValue, isRootServer())

    internal fun statusLabel(status: Status, provider: Provider, root: Boolean): String =
        when (status) {
            Status.READY ->
                when (provider) {
                    Provider.AYN -> "Connected (AYN)"
                    Provider.RETROID -> "Connected (Retroid)"
                    Provider.BUILT_IN -> "Connected (built-in)"
                    Provider.SHIZUKU ->
                        if (root) "Connected (Root)" else "Connected (Shizuku)"
                    Provider.NONE -> "Connected"
                }
            Status.PERMISSION_REQUIRED -> "Permission needed"
            Status.NOT_RUNNING -> "Shizuku not running"
            Status.NOT_INSTALLED -> "Optional (Shizuku)"
        }

    fun requestPermission(): Boolean {
        val current = binder ?: return false
        if (!pingBinder()) return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR)
            data.writeInt(PERMISSION_REQUEST_CODE)
            val ok = current.transact(TX_SERVICE_REQUEST_PERMISSION, data, reply, 0)
            if (ok) reply.readException()
            ok
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku requestPermission failed", e)
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun shizukuReadyNow(): Boolean = pingBinder() && hasPermission()

    val defaultBackend: Backend =
        object : Backend {
            override fun isReady(): Boolean =
                shizukuReadyNow() || BuiltInBridge.isAvailable()

            override fun runCommand(cmd: Array<String>, timeoutMs: Long): CommandResult? {
                if (shizukuReadyNow()) {
                    executeRemoteProcess(cmd, timeoutMs)?.let { return it }
                }
                if (BuiltInBridge.isAvailable()) return BuiltInBridge.runCommand(cmd, timeoutMs)
                return null
            }
        }

    private fun executeRemoteProcess(cmd: Array<String>, timeoutMs: Long): CommandResult? {
        val service = binder ?: return null
        if (!pingBinder() || !hasPermission()) return null
        val procBinder =
            run {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(SERVICE_DESCRIPTOR)
                    data.writeStringArray(cmd)
                    data.writeStringArray(null)
                    data.writeString(null)
                    if (!service.transact(TX_SERVICE_NEW_PROCESS, data, reply, 0)) return null
                    reply.readException()
                    reply.readStrongBinder()
                } catch (e: SecurityException) {
                    Log.w(TAG, "Shizuku permission denied for newProcess", e)
                    synchronized(lock) {
                        permissionGranted = false
                        updateCachedStatusLocked()
                    }
                    notifyListeners()
                    null
                } catch (e: Throwable) {
                    // Upstream Shizuku Server throws IllegalStateException if Runtime.exec fails.
                    Log.w(TAG, "Shizuku newProcess failed", e)
                    null
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            } ?: return null

        val stdoutPfd = readProcessStream(procBinder, TX_PROC_GET_INPUT)
        val stderrPfd = readProcessStream(procBinder, TX_PROC_GET_ERROR)
        val stdoutRef = AtomicReference(ReadResult("", truncated = false, ioError = false))
        val stderrRef = AtomicReference(ReadResult("", truncated = false, ioError = false))

        val outReader =
            stdoutPfd?.let { pfd ->
                Thread({ stdoutRef.set(drainLimited(pfd)) }, "KiraKira-ShizukuOut").also {
                    it.isDaemon = true
                    it.start()
                }
            }
        val errReader =
            stderrPfd?.let { pfd ->
                Thread({ stderrRef.set(drainLimited(pfd)) }, "KiraKira-ShizukuErr").also {
                    it.isDaemon = true
                    it.start()
                }
            }

        val finished = waitProcessWithTimeout(procBinder, timeoutMs)
        if (!finished) {
            destroyProcess(procBinder)
        }
        val outFinished = joinReader(outReader, 600L)
        val errFinished = joinReader(errReader, 300L)
        if (!outFinished || !errFinished) {
            destroyProcess(procBinder)
            closeQuietly(stdoutPfd)
            closeQuietly(stderrPfd)
            outReader?.interrupt()
            errReader?.interrupt()
        }
        val exitCode = if (finished) readProcessExitCode(procBinder) else -1
        val out = stdoutRef.get()
        val err = stderrRef.get()
        return CommandResult(
            exitCode = exitCode,
            stdout = out.text,
            stderr = err.text,
            truncated = out.truncated || err.truncated,
            incomplete = !finished || !outFinished || out.ioError,
        )
    }

    private fun joinReader(thread: Thread?, waitMs: Long): Boolean {
        if (thread == null) return true
        return try {
            thread.join(waitMs)
            !thread.isAlive
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor?) {
        if (pfd == null) return
        try {
            pfd.close()
        } catch (_: Throwable) {}
    }

    private fun readProcessStream(proc: IBinder, tx: Int): ParcelFileDescriptor? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR)
            if (!proc.transact(tx, data, reply, 0)) return null
            reply.readException()
            if (reply.readInt() != 0) ParcelFileDescriptor.CREATOR.createFromParcel(reply) else null
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun waitProcessWithTimeout(proc: IBinder, timeoutMs: Long): Boolean {
        val boundedMs = timeoutMs.coerceIn(100L, 10_000L)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR)
            data.writeLong(boundedMs)
            data.writeString("MILLISECONDS")
            if (proc.transact(TX_PROC_WAIT_FOR_TIMEOUT, data, reply, 0)) {
                reply.readException()
                reply.readInt() != 0
            } else {
                // Bounded polling fallback for older servers without waitForTimeout.
                pollProcessAlive(proc, boundedMs)
            }
        } catch (_: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun pollProcessAlive(proc: IBinder, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val alive = isProcessAlive(proc) ?: return false
            if (!alive) return true
            try {
                Thread.sleep(25L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    private fun isProcessAlive(proc: IBinder): Boolean? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR)
            if (!proc.transact(TX_PROC_ALIVE, data, reply, 0)) return null
            reply.readException()
            reply.readInt() != 0
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun readProcessExitCode(proc: IBinder): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR)
            if (!proc.transact(TX_PROC_EXIT_VALUE, data, reply, 0)) return -1
            reply.readException()
            reply.readInt()
        } catch (_: Throwable) {
            -1
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun destroyProcess(proc: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR)
            proc.transact(TX_PROC_DESTROY, data, reply, 0)
        } catch (_: Throwable) {} finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun drainLimited(pfd: ParcelFileDescriptor): ReadResult =
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                var truncated = false
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (total < MAX_OUTPUT_BYTES) {
                        val keep = minOf(n, MAX_OUTPUT_BYTES - total)
                        out.write(buf, 0, keep)
                        total += keep
                        if (keep < n) truncated = true
                    } else {
                        truncated = true
                    }
                }
                ReadResult(
                    text = String(out.toByteArray(), StandardCharsets.UTF_8),
                    truncated = truncated,
                    ioError = false,
                )
            }
        } catch (_: Throwable) {
            ReadResult("", truncated = false, ioError = true)
        }

    /**
     * Parse user-scoped `ps -A -o UID,ARGS` output into the subset of [candidates] currently
     * running under [userId]. Returns null if the output contains no valid process lines (e.g.
     * header-only or malformed output) so callers never prune valid sessions on partial output.
     */
    internal fun parseRunningPackages(
        psOutput: String,
        candidates: Collection<String>,
        userId: Int = 0,
    ): Set<String>? {
        if (psOutput.isBlank()) return null
        val wanted = HashSet<String>(candidates.size)
        for (c in candidates) {
            if (NowPlaying.isValidPackageName(c)) wanted.add(c)
        }
        val alive = HashSet<String>()
        var parsedProcesses = 0
        for (raw in psOutput.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val firstWs = line.indexOfFirst { it.isWhitespace() }
            if (firstWs <= 0) continue
            val uidToken = line.substring(0, firstWs)
            if (uidToken.equals("UID", ignoreCase = true) || uidToken.equals("USER", ignoreCase = true)) {
                continue
            }
            val uid = uidToken.toIntOrNull() ?: continue
            parsedProcesses++
            if (uid / PER_USER_RANGE != userId) continue
            val rest = line.substring(firstWs).trimStart()
            if (rest.isEmpty()) continue
            val argEnd = rest.indexOfFirst { it.isWhitespace() }
            val cmdToken = if (argEnd < 0) rest else rest.substring(0, argEnd)
            val colon = cmdToken.indexOf(':')
            val basePkg = if (colon > 0) cmdToken.substring(0, colon) else cmdToken
            if (basePkg in wanted) {
                alive.add(basePkg)
            }
        }
        if (parsedProcesses == 0) return null
        return alive
    }

    private fun helperCommand(sourceDir: String, vararg extra: String): Array<String> {
        val base =
            arrayOf(
                "/system/bin/app_process",
                "-Djava.class.path=$sourceDir",
                "/system/bin",
                TaskSnapshotHelper.CLASS_NAME,
            )
        return if (extra.isEmpty()) base else base + extra
    }

    /**
     * Ask the privileged helper to snapshot the current activity task stack across displays.
     * Returns null when Enhanced Access is unavailable or the helper fails.
     */
    fun queryTaskSnapshot(
        sourceDir: String,
        backend: Backend = defaultBackend,
        timeoutMs: Long = 4500L,
    ): SystemTracking.Snapshot? {
        if (sourceDir.isBlank() || !backend.isReady()) return null
        val result = backend.runCommand(helperCommand(sourceDir), timeoutMs)
        if (result == null) {
            logWarning("Task snapshot helper returned no result")
            return null
        }
        if (!result.succeeded || result.truncated || result.incomplete || result.stdout.isBlank()) {
            logWarning(
                "Task snapshot helper failed: exit=${result.exitCode} incomplete=${result.incomplete} " +
                    "truncated=${result.truncated} out=${result.stdout.take(160)} " +
                    "err=${result.stderr.take(160)}",
            )
            return null
        }
        val snapshot = SystemTracking.parseSnapshot(result.stdout)
        if (snapshot == null) {
            logWarning(
                "Task snapshot parse failed (${result.stdout.length} chars): ${result.stdout.take(160)}",
            )
        }
        return snapshot
    }

    /** Bring an existing task to the foreground without relaunching its activity. */
    fun focusTask(
        taskId: Int,
        sourceDir: String,
        expectedPackage: String,
        backend: Backend = defaultBackend,
        timeoutMs: Long = 3000L,
    ): Boolean {
        if (
            taskId <= 0 ||
                sourceDir.isBlank() ||
                !NowPlaying.isValidPackageName(expectedPackage) ||
                !backend.isReady()
        ) {
            return false
        }
        val result =
            backend.runCommand(
                helperCommand(sourceDir, "focus", taskId.toString(), expectedPackage),
                timeoutMs,
            ) ?: return false
        if (!result.succeeded || result.truncated || result.incomplete) {
            logWarning(
                "Task focus helper failed: exit=${result.exitCode} incomplete=${result.incomplete} " +
                    "err=${result.stderr.take(160)}",
            )
            return false
        }
        return true
    }

    private fun logWarning(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: Throwable) {}
    }

    fun forceStopCommand(packageName: String, userId: Int = currentUserId()): Array<String>? {
        if (
            userId < 0 ||
                !NowPlaying.isValidPackageName(packageName) ||
                packageName == NowPlaying.SELF_PACKAGE
        ) {
            return null
        }
        return arrayOf("am", "force-stop", "--user", userId.toString(), packageName)
    }

    fun forceStopPackage(
        packageName: String,
        backend: Backend = defaultBackend,
        userId: Int = currentUserId(),
    ): Boolean {
        if (!backend.isReady()) return false
        val cmd = forceStopCommand(packageName, userId) ?: return false
        val result = backend.runCommand(cmd) ?: return false
        return result.succeeded
    }

    internal fun screenshotCommand(): Array<String> = arrayOf("input", "keyevent", "120")

    internal fun sleepCommand(): Array<String> = arrayOf("input", "keyevent", "223")

    /** Trigger Android's native screenshot capture (KEYCODE_SYSRQ) via Enhanced Access. */
    fun takeScreenshot(backend: Backend = defaultBackend, timeoutMs: Long = 3500L): Boolean {
        if (!backend.isReady()) return false
        val result = backend.runCommand(screenshotCommand(), timeoutMs) ?: return false
        return result.succeeded
    }

    /** Put the handheld to sleep (KEYCODE_SLEEP) via Enhanced Access. */
    fun sleepDevice(backend: Backend = defaultBackend, timeoutMs: Long = 3500L): Boolean {
        if (!backend.isReady()) return false
        val result = backend.runCommand(sleepCommand(), timeoutMs) ?: return false
        return result.succeeded
    }

    /**
     * Query which packages from [candidates] currently have a live OS process for [userId].
     * Returns null if Enhanced Access is unavailable, the probe fails, or output is truncated /
     * incomplete / header-only (never prune on unreliable output).
     */
    fun queryRunningPackages(
        candidates: Collection<String>,
        backend: Backend = defaultBackend,
        userId: Int = currentUserId(),
    ): Set<String>? {
        if (!backend.isReady()) return null
        if (candidates.isEmpty()) return emptySet()
        val result = backend.runCommand(arrayOf("ps", "-A", "-o", "UID,ARGS")) ?: return null
        if (!result.succeeded || result.truncated || result.incomplete || result.stdout.isBlank()) {
            return null
        }
        return parseRunningPackages(result.stdout, candidates, userId)
    }

    /**
     * Force-stop a game and its non-shared companion apps using Enhanced Access for [userId].
     */
    fun quitSession(
        session: SuspendedGame,
        closeCompanionOnQuit: Boolean,
        otherSessions: Collection<SuspendedGame> = emptyList(),
        protectedPackages: Collection<String> = emptyList(),
        backend: Backend = defaultBackend,
        userId: Int = currentUserId(),
    ): QuitResult {
        if (!backend.isReady()) {
            return QuitResult(
                stoppedGame = false,
                stoppedCompanions = 0,
                failedPackages = emptyList(),
                usedEnhancedAccess = false,
            )
        }
        val targets =
            NowPlaying.packagesToStop(
                session = session,
                closeCompanionOnQuit = closeCompanionOnQuit,
                otherSessions = otherSessions,
                protectedPackages = protectedPackages,
            )
        var stoppedGame = false
        var stoppedCompanions = 0
        val failed = ArrayList<String>()
        for (pkg in targets) {
            val ok = forceStopPackage(pkg, backend, userId)
            if (ok) {
                if (pkg == session.packageName) stoppedGame = true else stoppedCompanions++
            } else {
                failed.add(pkg)
            }
        }
        return QuitResult(
            stoppedGame = stoppedGame,
            stoppedCompanions = stoppedCompanions,
            failedPackages = failed,
            usedEnhancedAccess = true,
        )
    }
}
