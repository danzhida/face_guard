package com.faceguard.app

import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.faceguard.engine.EngineCore
import com.faceguard.ipc.FaceResult
import com.faceguard.ipc.IFaceCallback
import com.faceguard.ipc.IFaceEngine

/**
 * 引擎调用抽象：双进程走 Binder，单进程直接调 EngineCore。
 * C3 实验只改这一层的实现，界面与埋点完全一致。
 */
interface EngineApi {
    fun analyze(
        y: ByteArray, uv: ByteArray,
        width: Int, height: Int,
        rowStrideY: Int, rowStrideUv: Int, vOffset: Int,
        rotation: Int, seq: Int, captureMs: Long
    )

    fun configure(threads: Int, queueCapacity: Int, int8: Boolean)
    fun statsJson(): String
    fun resetStats()
    fun enginePid(): Int

    /** 故障注入：让推理进程自行退出（单进程实现为空操作）。 */
    fun crashForTest()

    fun close()

    /** 结果回调在哪个线程都可以，界面侧自己 post 到主线程。 */
    var onResult: ((FaceResult) -> Unit)?

    /** 服务端死亡（Binder died / 调用抛 RemoteException）时回调，界面据此重连。 */
    var onConnectionLost: (() -> Unit)?

    /** UI 侧的 IPC 计数（单进程模式下恒为 0）。 */
    val ipc: IpcStats
}

/** 双进程：AIDL 代理，带死亡监听与调用失败计数。 */
class BinderEngine(private val remote: IFaceEngine) : EngineApi {

    override var onResult: ((FaceResult) -> Unit)? = null
    override var onConnectionLost: (() -> Unit)? = null
    override val ipc = IpcStats()

    private val handler = Handler(Looper.getMainLooper())
    private val binder: IBinder = remote.asBinder()
    @Volatile private var dead = false

    private val death = IBinder.DeathRecipient {
        dead = true
        Log.w(TAG, "引擎进程已终止（Binder died）")
        handler.post { onConnectionLost?.invoke() }
    }

    init {
        runCatching { binder.linkToDeath(death, 0) }
    }

    private val callback = object : IFaceCallback.Stub() {
        override fun onResult(result: FaceResult) {
            handler.post { onResult?.invoke(result) }
        }
    }

    override fun analyze(
        y: ByteArray, uv: ByteArray,
        width: Int, height: Int,
        rowStrideY: Int, rowStrideUv: Int, vOffset: Int,
        rotation: Int, seq: Int, captureMs: Long
    ) {
        if (dead) return
        ipc.requests++
        try {
            remote.analyze(
                y, uv, width, height, rowStrideY, rowStrideUv, vOffset,
                rotation, seq, captureMs, callback
            )
        } catch (e: Throwable) {
            ipc.recordFailure()
            dead = true
            Log.e(TAG, "analyze 失败", e)
            handler.post { onConnectionLost?.invoke() }
        }
    }

    override fun configure(threads: Int, queueCapacity: Int, int8: Boolean) {
        try {
            remote.configure(threads, queueCapacity, int8)
        } catch (e: Throwable) {
            ipc.recordFailure()
            Log.e(TAG, "configure 失败", e)
        }
    }

    /** statsJson 是同步调用，用它测一次 IPC 往返时延。 */
    override fun statsJson(): String {
        if (dead) return ""
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val s = remote.statsJson()
            ipc.recordRoundTrip((SystemClock.elapsedRealtime() - t0).toDouble())
            s
        } catch (e: Throwable) {
            ipc.recordFailure()
            dead = true
            handler.post { onConnectionLost?.invoke() }
            ""
        }
    }

    override fun resetStats() = runCatching { remote.resetStats() }.getOrNull() ?: Unit

    override fun enginePid(): Int = try {
        remote.enginePid()
    } catch (e: Throwable) {
        -1
    }

    override fun crashForTest() {
        runCatching { remote.crashForTest() }
    }

    override fun close() {
        onResult = null
        onConnectionLost = null
        runCatching { binder.unlinkToDeath(death, 0) }
    }

    private companion object {
        const val TAG = "FaceGuard"
    }
}

/** 单进程：直接调用引擎核心，省掉 Binder 与跨进程拷贝。 */
class LocalEngine(private val core: EngineCore) : EngineApi {

    override var onResult: ((FaceResult) -> Unit)? = null
    override var onConnectionLost: (() -> Unit)? = null
    override val ipc = IpcStats()

    private val handler = Handler(Looper.getMainLooper())

    override fun analyze(
        y: ByteArray, uv: ByteArray,
        width: Int, height: Int,
        rowStrideY: Int, rowStrideUv: Int, vOffset: Int,
        rotation: Int, seq: Int, captureMs: Long
    ) {
        ipc.requests++
        core.enqueue(
            y, uv, width, height, rowStrideY, rowStrideUv, vOffset,
            rotation, seq, captureMs
        ) { r ->
            handler.post { onResult?.invoke(r) }
        }
    }

    override fun configure(threads: Int, queueCapacity: Int, int8: Boolean) =
        core.configure(threads, queueCapacity, int8)

    override fun statsJson(): String = core.statsJson()

    override fun resetStats() = core.resetStats()

    override fun enginePid(): Int = core.enginePid()

    override fun crashForTest() {
        // 单进程模式下杀进程等于杀自己，没有“服务端”可杀，保持无操作。
        Log.w("FaceGuard", "crashForTest 在单进程模式下不生效")
    }

    override fun close() {
        onResult = null
        onConnectionLost = null
    }
}