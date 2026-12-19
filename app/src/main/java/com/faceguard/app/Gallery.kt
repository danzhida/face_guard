package com.faceguard.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地人脸库：姓名 -> 512 维特征（多张取平均）。
 * 存在 SharedPreferences 里，不涉及训练，只是把向量存起来。
 */
class Gallery(context: Context) {

    private val sp = context.getSharedPreferences("gallery", Context.MODE_PRIVATE)

    /**
     * 模板版本。v2 = 修正了对齐变换的逆映射（v1 的模板是基于错误裁剪算出来的，
     * 会导致不同人相似度异常偏高），版本不符时清空旧模板并要求重新注册。
     */
    @Volatile var clearedForUpgrade = false
        private set

    init {
        if (sp.getInt("ver", 1) < 2) {
            val had = (sp.getString("db", "")?.length ?: 0) > 10
            sp.edit().remove("db").putInt("ver", 2).apply()
            clearedForUpgrade = had
        }
    }

    fun load(): MutableMap<String, FloatArray> {
        val out = LinkedHashMap<String, FloatArray>()
        val raw = sp.getString("db", "{}") ?: "{}"
        runCatching {
            val obj = JSONObject(raw)
            for (name in obj.keys()) {
                val arr = obj.getJSONArray(name)
                val v = FloatArray(arr.length()) { arr.getDouble(it).toFloat() }
                if (v.isNotEmpty()) out[name] = v
            }
        }
        return out
    }

    fun save(map: Map<String, FloatArray>) {
        val obj = JSONObject()
        for ((name, v) in map) {
            val arr = JSONArray()
            v.forEach { arr.put(it.toDouble()) }
            obj.put(name, arr)
        }
        sp.edit().putString("db", obj.toString()).apply()
    }

    fun register(name: String, emb: FloatArray) {
        val map = load()
        map[name] = emb
        save(map)
    }

    fun remove(name: String): Boolean {
        val map = load()
        val hit = map.remove(name) != null
        save(map)
        return hit
    }

    fun names(): List<String> = load().keys.toList()

    /**
     * 在库里找最像的人。返回 (姓名, 余弦相似度)，最高分低于 threshold 时返回 null（未知身份）。
     */
    fun match(emb: FloatArray, threshold: Float): Pair<String, Float>? {
        if (emb.isEmpty()) return null
        var bestName: String? = null
        var bestScore = -1f
        for ((name, v) in load()) {
            if (v.size != emb.size) continue
            val cos = cosine(emb, v)
            if (cos > bestScore) {
                bestScore = cos
                bestName = name
            }
        }
        return if (bestName != null && bestScore >= threshold) bestName to bestScore else null
    }

    companion object {
        fun cosine(a: FloatArray, b: FloatArray): Float {
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            val d = Math.sqrt(na.toDouble()) * Math.sqrt(nb.toDouble())
            return if (d == 0.0) 0f else (dot / d).toFloat()
        }

        /** 多张注册照片取平均后重新归一化。 */
        fun average(list: List<FloatArray>): FloatArray {
            if (list.isEmpty()) return FloatArray(0)
            val out = FloatArray(list[0].size)
            for (v in list) for (i in v.indices) out[i] += v[i]
            var norm = 0f
            for (i in out.indices) {
                out[i] /= list.size
                norm += out[i] * out[i]
            }
            norm = Math.sqrt(norm.toDouble()).toFloat()
            if (norm > 0f) for (i in out.indices) out[i] /= norm
            return out
        }
    }
}