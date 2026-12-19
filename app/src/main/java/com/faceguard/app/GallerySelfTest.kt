package com.faceguard.app

import android.content.Context
import kotlin.math.sqrt

/**
 * 人脸库自检：不依赖相机，直接验证注册 / 匹配 / 重复检测 / 删除四条逻辑。
 * 结果写入 files/gallery_test.txt，便于 adb 拉取核对。
 */
object GallerySelfTest {

    private fun vec(seed: Long, noise: Float = 0f): FloatArray {
        var s = seed
        val v = FloatArray(512)
        for (i in v.indices) {
            s = s * 6364136223846793005L + 1442695040888963407L
            val base = ((s ushr 33).toInt() % 1000) / 1000f - 0.5f
            v[i] = base + noise * (((i % 7) - 3) / 10f)
        }
        var n = 0f
        for (x in v) n += x * x
        n = sqrt(n)
        for (i in v.indices) v[i] /= n
        return v
    }

    fun run(ctx: Context): String {
        val sb = StringBuilder()
        var pass = 0
        var fail = 0
        fun check(name: String, ok: Boolean, detail: String) {
            if (ok) pass++ else fail++
            sb.append(if (ok) "PASS " else "FAIL ").append(name).append(" | ").append(detail).append('\n')
        }

        val g = Gallery(ctx)
        val backup = g.load()
        try {
            val a = vec(11L)
            val b = vec(11L, noise = 0.15f)   // 同一个人：加一点噪声
            val c = vec(999L)                 // 另一个人

            g.register("自检A", a)
            g.register("自检B", b)
            g.register("自检C", c)

            val names = g.names()
            check("注册后名单", names.containsAll(listOf("自检A", "自检B", "自检C")), names.joinToString(","))

            val hit = g.match(a, 0.45f)
            check("自检A 能匹配自己", hit != null && hit.first == "自检A", "命中=${hit?.first} 分值=${hit?.second}")

            val cosAB = Gallery.cosine(a, b)
            check("同一人不同帧余弦 > 0.70（重复注册判据）", cosAB >= 0.70f, "cos=%.4f".format(cosAB))

            val cosAC = Gallery.cosine(a, c)
            check("不同人余弦 < 0.45（不应误识）", cosAC < 0.45f, "cos=%.4f".format(cosAC))

            val avg = Gallery.average(listOf(a, b, a))
            check("平均模板与原始余弦 > 0.95", Gallery.cosine(avg, a) > 0.95f, "cos=%.4f".format(Gallery.cosine(avg, a)))

            val stranger = vec(424242L)   // 从未注册的人
            val miss = g.match(stranger, 0.45f)
            check("未注册的人应拒识", miss == null, "命中=${miss?.first} 分值=${miss?.second}")

            val removed = g.remove("自检B")
            check("删除模板", removed && !g.names().contains("自检B"), "剩余=" + g.names().joinToString(","))

            val removedAgain = g.remove("自检B")
            check("重复删除返回 false", !removedAgain, "第二次删除=$removedAgain")
        } finally {
            g.save(backup)   // 还原真实库，自检不污染数据
            sb.append("restored=").append(backup.keys.joinToString(",")).append('\n')
        }
        sb.append("RESULT pass=").append(pass).append(" fail=").append(fail).append('\n')
        val text = sb.toString()
        runCatching { ctx.openFileOutput("gallery_test.txt", Context.MODE_PRIVATE).use { it.write(text.toByteArray()) } }
        return text
    }
}