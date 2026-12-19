package com.faceguard.app

/**
 * 状态采集层：只负责把分散在三个来源的指标收拢成一个不可变快照。
 *
 * 数据来源：
 *  1) 引擎进程的 statsJson()（analyzed/dropped/queue/p50/p95/permits/inflight/...）
 *  2) UI 进程自己的 Binder 计数（IpcStats）
 *  3) 界面层的帧计数（frames/drops）
 *
 * 后续换 UI（表格、折线、时序图）只需要消费 StatusSnapshot，不用碰采集逻辑。
 */
data class EngineStats(
    val analyzed: Int = 0,
    val dropped: Int = 0,
    val queue: Int = 0,
    val permits: Int = -1,
    val inflight: Int = 0,
    val threads: Int = 0,
    val capacity: Int = 0,
    val int8: Boolean = false,
    val pid: Int = -1,
    val p50: Int = 0,
    val p95: Int = 0,
    val max: Int = 0,
    val cpuMs: Long = 0,
    val timing: String = ""
) {
    companion object {
        fun parse(json: String): EngineStats? {
            if (json.isBlank()) return null
            return runCatching {
                val o = org.json.JSONObject(json)
                EngineStats(
                    analyzed = o.optInt("analyzed"),
                    dropped = o.optInt("dropped"),
                    queue = o.optInt("queue"),
                    permits = o.optInt("permits", -1),
                    inflight = o.optInt("inflight"),
                    threads = o.optInt("threads"),
                    capacity = o.optInt("capacity"),
                    int8 = o.optBoolean("int8"),
                    pid = o.optInt("pid", -1),
                    p50 = o.optInt("p50"),
                    p95 = o.optInt("p95"),
                    max = o.optInt("max"),
                    cpuMs = o.optLong("cpuMs"),
                    timing = o.optString("timing")
                )
            }.getOrNull()
        }
    }
}

/** UI 进程侧的 Binder 计数：能反映“请求了多少次、失败几次、一次往返多久”。 */
class IpcStats {
    @Volatile var requests = 0
    @Volatile var ok = 0
    @Volatile var fail = 0
    @Volatile var lastMs = 0.0
    @Volatile var sumMs = 0.0
        private set

    fun recordRoundTrip(ms: Double) {
        lastMs = ms
        sumMs += ms
        ok++
    }

    fun recordFailure() {
        fail++
    }

    fun avgMs(): Double = if (ok > 0) sumMs / ok else 0.0

    fun reset() {
        requests = 0; ok = 0; fail = 0; lastMs = 0.0; sumMs = 0.0
    }
}

enum class Conn { CONNECTED, DISCONNECTED, RECONNECTING }

/** 一帧状态快照；render() 只是默认排版，换 UI 时替换它即可。 */
data class StatusSnapshot(
    val uiPid: Int,
    val enginePid: Int,
    val dual: Boolean,
    val conn: Conn,
    val stats: EngineStats?,
    val ipc: IpcStats,
    val frames: Long,
    val drops: Long,
    val fps: Double,
    val lastE2eMs: Long,
    val lastDetMs: Float,
    val lastPostMs: Float,
    val lastWorker: Int
) {
    fun render(): String {
        val s = stats
        val role = if (dual) "双进程" else "单进程"
        return buildString {
            append("[$role] ui=${uiPid}")
            if (dual) append(" engine=${s?.pid ?: "?"}") else append(" engine=同进程")
            append(" conn=${conn.name}\n")
            if (s != null) {
                append("IPC 请求=${ipc.requests} 失败=${ipc.fail} 往返=${"%.2f".format(ipc.lastMs)}ms 均=${"%.2f".format(ipc.avgMs())}ms\n")
                append("许可=${if (s.permits >= 0) s.permits else "∞"} 在途=${s.inflight} 队列=${s.queue} 线程=${s.threads}\n")
                append("已处理=${s.analyzed} 丢弃=${s.dropped} 精度=${if (s.int8) "INT8" else "FP32"}\n")
                append("处理 P50=${s.p50} P95=${s.p95} max=${s.max}ms cpu=${s.cpuMs}ms\n")
            } else {
                append("引擎状态：无响应\n")
            }
            append("本页 frame=$frames drop=$drops fps=${"%.1f".format(fps)}")
            append(" e2e=${lastE2eMs}ms det=${"%.1f".format(lastDetMs)} post=${"%.1f".format(lastPostMs)} w=$lastWorker")
        }
    }
}