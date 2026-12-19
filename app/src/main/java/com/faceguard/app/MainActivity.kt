package com.faceguard.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.Trace
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.faceguard.app.databinding.ActivityMainBinding
import com.faceguard.engine.EngineCore
import com.faceguard.engine.EngineService
import com.faceguard.ipc.FaceResult
import com.faceguard.ipc.IFaceEngine
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var engine: EngineApi? = null
    private var localCore: EngineCore? = null
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var lensFacing = CameraSelector.DEFAULT_FRONT_CAMERA

    private var writer: BufferedWriter? = null
    private var runTag = "manual"
    private var autoStopSeconds = 0

    private val seq = AtomicInteger(0)
    private var dumpFrames = 3
    private val busy = AtomicBoolean(false)
    private var frameLatch: CountDownLatch? = null
    private var frameCount = 0
    private var dropCount = 0
    private var lastStats = ""

    private var threads = 2
    private var queueCap = 8
    private var int8 = true
    private var dual = true
    private var serialCapture = false

    private val bound = AtomicBoolean(false)
    @Volatile private var conn: Conn = Conn.DISCONNECTED
    private var reconnects = 0
    private val startedAt = SystemClock.elapsedRealtime()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val remote = IFaceEngine.Stub.asInterface(service)
            val api = BinderEngine(remote)
            api.onResult = ::onResult
            api.onConnectionLost = { onEngineLost() }
            engine = api
            api.configure(threads, queueCap, int8)
            bound.set(true)
            conn = Conn.CONNECTED
            reconnects = 0
            Log.i(TAG, "engine bound pid=${runCatching { api.enginePid() }.getOrNull()}")
            startCamera()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound.set(false)
            onEngineLost()
        }

        override fun onBindingDied(name: ComponentName?) {
            bound.set(false)
            onEngineLost()
        }
    }

    /** 推理进程异常终止：界面上先给出提示，再自动重连（要求书：验证断连提示、超时与重连）。 */
    private fun onEngineLost() {
        if (!dual) return
        conn = Conn.DISCONNECTED
        runOnUiThread {
            binding.statsText.text = "引擎进程已终止，正在重连（第 ${reconnects + 1} 次）…"
            binding.chipConn.text = "● 重连中（第 ${reconnects + 1} 次）"
            binding.chipConn.setTextColor(ContextCompat.getColor(this, R.color.fg_warn))
        }
        if (reconnects >= 5) {
            runOnUiThread {
                binding.statsText.text = "重连失败（已尝试 ${reconnects} 次），请检查推理服务"
                binding.chipConn.text = "● 连接失败"
                binding.chipConn.setTextColor(ContextCompat.getColor(this, R.color.fg_err))
            }
            return
        }
        reconnects++
        conn = Conn.RECONNECTING
        mainHandler.postDelayed({ restartEngine() }, 600)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 长按状态条 = 故障注入：让推理进程自杀，验证断连提示与重连
        binding.statsText.setOnLongClickListener {
            engine?.crashForTest()
            true
        }

        parseIntent()
        initUi()
        setupGallery()

        if (gallery.clearedForUpgrade) {
            toast("对齐算法已修正，旧人脸模板已清除，请重新注册")
        }

        if (intent?.getBooleanExtra("gtest", false) == true) {
            val r = GallerySelfTest.run(this)
            toast(if (r.contains("fail=0")) "人脸库自检通过" else "人脸库自检有失败项")
            binding.statsText.text = r
        }

        if (intent?.getBooleanExtra("embtest", false) == true) {
            runEmbeddingTest()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startEverything()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    // ---------------- 人脸库：注册 / 删除 / 识别 ----------------

    private val gallery by lazy { Gallery(this) }
    private var regName: String? = null
    private val regBuf = ArrayList<FloatArray>()

    /** 识别阈值：余弦 >= 该值判为库里的人，否则算陌生人。 */
    private var idThreshold = 0.45f

    private fun setupGallery() {
        binding.preview.setOnLongClickListener {
            showGalleryDialog()
            true
        }
    }

    private fun showGalleryDialog() {
        val box = android.widget.LinearLayout(this)
        box.orientation = android.widget.LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad, pad, pad)

        val input = android.widget.EditText(this)
        input.hint = "姓名（注册时填）"
        box.addView(input)

        val names = gallery.names()
        val tip = android.widget.TextView(this)
        tip.text = if (names.isEmpty()) "库里暂无注册人员" else "已注册：" + names.joinToString("、")
        tip.textSize = 13f
        box.addView(tip)

        val threshold = android.widget.EditText(this)
        threshold.setText(idThreshold.toString())
        threshold.hint = "识别阈值（0.30–0.60）"
        box.addView(threshold)

        val consent = android.widget.CheckBox(this)
        consent.text = "本人已知悉并同意采集人脸模板（仅存本机）"
        consent.textSize = 12f
        box.addView(consent)

        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("人脸库")
            .setView(box)
            .setPositiveButton("注册", null)
            .setNeutralButton("删除", null)
            .setNegativeButton("关闭", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    toast("请先填姓名")
                    return@setOnClickListener
                }
                if (!consent.isChecked) {
                    toast("请先勾选知情同意")
                    return@setOnClickListener
                }
                idThreshold = threshold.text.toString().toFloatOrNull()?.coerceIn(0.1f, 0.95f) ?: idThreshold
                regName = name
                regBuf.clear()
                dlg.dismiss()
                toast("请正对镜头，正在采集 10 帧…")
            }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    toast("要删谁？在上面填姓名")
                    return@setOnClickListener
                }
                toast(if (gallery.remove(name)) "已删除 $name" else "库里没有 $name")
                dlg.dismiss()
            }
        }
        dlg.show()
    }

    private fun toast(msg: String) =
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    /**
     * 特征自检：对同一张图的两个人分别取 512 维特征并算余弦。
     * 用于确认“对齐/识别”没坏——不同人余弦应显著低于 0.45，同一人应接近 1。
     */
    private fun runEmbeddingTest() {
        Thread {
            val out = StringBuilder()
            val vecs = HashMap<String, FloatArray>()
            try {
                val core = com.faceguard.engine.EngineCore(applicationContext)
                core.configure(2, 8, false)
                val dir = getExternalFilesDir(null)
                for (nm in listOf("image_T1.jpg", "image_F1.jpg", "image_F2.jpg")) {
                    val f = java.io.File(dir, nm)
                    if (!f.exists()) {
                        out.append("missing ").append(nm).append('\n'); continue
                    }
                    val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                    if (bmp == null) {
                        out.append("decode fail ").append(nm).append('\n'); continue
                    }
                    val w = bmp.width; val hh = bmp.height
                    val px = IntArray(w * hh)
                    bmp.getPixels(px, 0, w, 0, 0, w, hh)
                    val emb = core.embedFirst(px, w, hh)
                    out.append(nm).append(" ").append(w).append('x').append(hh)
                        .append(" dim=").append(emb?.size ?: -1)
                    if (emb != null) {
                        var n = 0f; for (v in emb) n += v * v
                        out.append(" norm=").append("%.3f".format(kotlin.math.sqrt(n)))
                        vecs[nm] = emb
                    }
                    out.append('\n')
                    bmp.recycle()
                }
                val t1 = vecs["image_T1.jpg"]
                val f1 = vecs["image_F1.jpg"]
                val f2 = vecs["image_F2.jpg"]
                if (t1 != null && f1 != null) out.append("cos(T1,F1)=")
                    .append("%.4f".format(Gallery.cosine(t1, f1))).append('\n')
                if (t1 != null && f2 != null) out.append("cos(T1,F2)=")
                    .append("%.4f".format(Gallery.cosine(t1, f2))).append('\n')
                if (f1 != null && f2 != null) out.append("cos(F1,F2)=")
                    .append("%.4f".format(Gallery.cosine(f1, f2))).append('\n')
                core.shutdown()
            } catch (t: Throwable) {
                out.append("ERR ").append(t.toString()).append('\n')
            }
            val text = out.toString()
            runCatching {
                openFileOutput("emb_test.txt", MODE_PRIVATE).use { it.write(text.toByteArray()) }
            }
            runOnUiThread { toast("特征自检完成") }
        }.start()
    }

    /** 注册采集：每次只处理单张真人脸，凑够 10 帧取平均。 */
    private fun collectForRegister(faces: List<com.faceguard.ipc.FaceBox>) {
        val name = regName ?: return
        if (faces.size != 1) return
        val f = faces[0]
        if (f.embedding.size != 512) return
        if (f.realScore < 0.6f) return
        regBuf.add(f.embedding.copyOf())
        if (regBuf.size % 3 == 0 && regBuf.size < 10) {
            toast("采集中 ${regBuf.size}/10（保持正脸）")
        }
        if (regBuf.size >= 10) {
            val avg = Gallery.average(regBuf)
            regName = null
            regBuf.clear()
            // 重复注册处理：与库里其他人比对，相似度过高时先确认
            var dupName: String? = null
            var dupScore = 0f
            val all = gallery.load()
            for ((other, emb) in all) {
                if (other == name) continue
                val c = Gallery.cosine(avg, emb)
                if (c > dupScore) {
                    dupScore = c
                    dupName = other
                }
            }
            if (dupName != null && dupScore >= 0.70f) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("疑似重复注册")
                    .setMessage("本次采集与「$dupName」的相似度为 ${"%.2f".format(dupScore)}，可能是同一人。仍要注册为「$name」吗？")
                    .setPositiveButton("仍然注册") { _, _ ->
                        gallery.register(name, avg)
                        toast("已注册 $name（覆盖同名模板）")
                    }
                    .setNegativeButton("放弃", null)
                    .show()
            } else {
                gallery.register(name, avg)
                toast("已注册 $name（10 帧平均）")
            }
        }
    }

    /** 逐张脸给出显示文字：认出来就名字+分数，否则陌生人；非真人只报 FAKE。 */
    private fun labelFor(f: com.faceguard.ipc.FaceBox): FaceLabel {
        if (f.realScore < 0.5f) return FaceLabel("FAKE", f.realScore, false)
        val hit = gallery.match(f.embedding, idThreshold)
        return if (hit != null) FaceLabel(hit.first, hit.second, true)
        else FaceLabel("陌生人", f.realScore, false)
    }

    private fun parseIntent() {
        val i = intent ?: return
        runTag = i.getStringExtra("config") ?: "manual"
        autoStopSeconds = i.getIntExtra("seconds", 0)
        if (i.hasExtra("threads")) threads = i.getIntExtra("threads", 2)
        if (i.hasExtra("queue")) queueCap = i.getIntExtra("queue", 8)
        if (i.hasExtra("int8")) int8 = i.getBooleanExtra("int8", true)
        (i.getStringExtra("mode"))?.let { dual = it != "single" }
        (i.getStringExtra("capture"))?.let { serialCapture = it == "serial" }
    }

    private fun initUi() {
        binding.preview.scaleType = androidx.camera.view.PreviewView.ScaleType.FIT_CENTER
        updateChips()
        binding.btnCamera.setOnClickListener { switchCamera() }
        binding.btnGallery.setOnClickListener {
            startActivity(android.content.Intent(this, GalleryActivity::class.java))
        }
        binding.btnSettings.setOnClickListener { openDebugSheet() }
        listOf(binding.chipThreads, binding.chipQueue, binding.chipModel, binding.chipCapture)
            .forEach { it.setOnClickListener { openDebugSheet() } }
    }

    private fun updateChips() {
        binding.chipThreads.text = "线程 $threads"
        binding.chipQueue.text = if (queueCap == 0) "队列 无界" else "队列 $queueCap"
        binding.chipModel.text = "精度 " + if (int8) "INT8" else "FP32"
        binding.chipCapture.text = "采集 " + if (serialCapture) "串行" else "流水"
    }

    private fun setChip(tv: android.widget.TextView, on: Boolean) {
        tv.setBackgroundResource(if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
        tv.setTextColor(ContextCompat.getColor(this, if (on) R.color.fg_on_accent else R.color.fg_text))
    }

    /** 调试面板：把原来五个 Spinner 收进 BottomSheet，改完点“应用参数”才生效。 */
    private fun openDebugSheet() {
        val v = layoutInflater.inflate(R.layout.sheet_debug, null)
        var tThreads = threads
        var tQueue = queueCap
        var tInt8 = int8
        var tDual = dual
        var tSerial = serialCapture

        fun mark() {
            setChip(v.findViewById(R.id.th1), tThreads == 1)
            setChip(v.findViewById(R.id.th2), tThreads == 2)
            setChip(v.findViewById(R.id.th4), tThreads == 4)
            setChip(v.findViewById(R.id.q2), tQueue == 2)
            setChip(v.findViewById(R.id.q8), tQueue == 8)
            setChip(v.findViewById(R.id.qinf), tQueue == 0)
            setChip(v.findViewById(R.id.fp32), !tInt8)
            setChip(v.findViewById(R.id.int8), tInt8)
            setChip(v.findViewById(R.id.single), !tDual)
            setChip(v.findViewById(R.id.dual), tDual)
            setChip(v.findViewById(R.id.pipeline), !tSerial)
            setChip(v.findViewById(R.id.serial), tSerial)
        }
        mark()

        v.findViewById<android.view.View>(R.id.th1).setOnClickListener { tThreads = 1; mark() }
        v.findViewById<android.view.View>(R.id.th2).setOnClickListener { tThreads = 2; mark() }
        v.findViewById<android.view.View>(R.id.th4).setOnClickListener { tThreads = 4; mark() }
        v.findViewById<android.view.View>(R.id.q2).setOnClickListener { tQueue = 2; mark() }
        v.findViewById<android.view.View>(R.id.q8).setOnClickListener { tQueue = 8; mark() }
        v.findViewById<android.view.View>(R.id.qinf).setOnClickListener { tQueue = 0; mark() }
        v.findViewById<android.view.View>(R.id.fp32).setOnClickListener { tInt8 = false; mark() }
        v.findViewById<android.view.View>(R.id.int8).setOnClickListener { tInt8 = true; mark() }
        v.findViewById<android.view.View>(R.id.single).setOnClickListener { tDual = false; mark() }
        v.findViewById<android.view.View>(R.id.dual).setOnClickListener { tDual = true; mark() }
        v.findViewById<android.view.View>(R.id.pipeline).setOnClickListener { tSerial = false; mark() }
        v.findViewById<android.view.View>(R.id.serial).setOnClickListener { tSerial = true; mark() }

        val seek = v.findViewById<android.widget.SeekBar>(R.id.seekThreshold)
        val tvTh = v.findViewById<android.widget.TextView>(R.id.tvThreshold)
        seek.progress = (idThreshold * 100).toInt().coerceIn(0, 100)
        tvTh.text = String.format("%.2f", idThreshold)
        seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                tvTh.text = String.format("%.2f", p / 100f)
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })

        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        dialog.setContentView(v)
        v.findViewById<android.view.View>(R.id.btnApply).setOnClickListener {
            val dualChanged = tDual != dual
            val captureChanged = tSerial != serialCapture
            threads = tThreads
            queueCap = tQueue
            int8 = tInt8
            dual = tDual
            serialCapture = tSerial
            idThreshold = (seek.progress / 100f).coerceIn(0.1f, 0.95f)
            updateChips()
            engine?.configure(threads, queueCap, int8)
            Log.i(TAG, "configure threads=$threads queue=$queueCap int8=$int8 dual=$dual serial=$serialCapture th=$idThreshold")
            if (dualChanged) restartEngine() else if (captureChanged) startCamera()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun switchCamera() {
        lensFacing = if (lensFacing == CameraSelector.DEFAULT_FRONT_CAMERA)
            CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        toast(if (lensFacing == CameraSelector.DEFAULT_FRONT_CAMERA) "前置摄像头" else "后置摄像头")
        startCamera()
    }

    private fun startEverything() {
        openCsv()
        restartEngine()
        if (autoStopSeconds > 0) {
            mainHandler.postDelayed({
                Log.i(TAG, "auto stop after ${autoStopSeconds}s frames=$frameCount drops=$dropCount")
                finish()
            }, autoStopSeconds * 1000L)
        }
    }

    private fun restartEngine() {
        engine?.close()
        engine = null
        // 重连前先解绑，避免同一连接对象被重复注册导致 onServiceConnected 触发多次
        if (bound.get()) {
            runCatching { unbindService(connection) }
            bound.set(false)
        }

        if (dual) {
            val intent = Intent(this, EngineService::class.java)
            startService(intent)
            bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } else {
            val core = EngineCore(applicationContext)
            core.configure(threads, queueCap, int8)
            Thread { core.warmUp() }.start()
            localCore = core
            val api = LocalEngine(core)
            api.onResult = ::onResult
            engine = api
            startCamera()
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val resSel = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resSel)
                    .setBackpressureStrategy(
                        if (serialCapture) ImageAnalysis.STRATEGY_BLOCK_PRODUCER
                        else ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                    )
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { proxy -> handleFrame(proxy) }
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(binding.preview.surfaceProvider)
                p.unbindAll()
                camera = p.bindToLifecycle(
                    this, lensFacing, preview, analysis
                )
                Log.i(TAG, "camera bound serial=$serialCapture lens=${if (lensFacing == CameraSelector.DEFAULT_FRONT_CAMERA) "front" else "back"}")
            } catch (t: Throwable) {
                Log.e(TAG, "相机启动失败", t)
                Toast.makeText(this, "相机启动失败: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleFrame(proxy: ImageProxy) {
        try {
            val img = proxy.image ?: return
            val w = img.width
            val h = img.height
            if (w <= 0 || h <= 0) return

            val yPlane = img.planes[0]
            val uPlane = img.planes[1]
            val vPlane = img.planes[2]
            val yRow = yPlane.rowStride
            val yBytes = ByteArray(yRow * h)
            yPlane.buffer.rewind()
            yPlane.buffer.get(yBytes, 0, min(yBytes.size, yPlane.buffer.remaining()))

            val cw = w / 2
            val ch = h / 2
            val uSize = cw * ch
            val uv = ByteArray(uSize * 2)
            copyPlane(uPlane, uv, 0, cw, ch)
            copyPlane(vPlane, uv, uSize, cw, ch)

            if (dumpFrames > 0) {
                dumpFrames--
                runCatching {
                    val argb = com.faceguard.engine.ImageOps.yuvToArgb(
                        yBytes, uv, w, h, yRow, cw, uSize
                    )
                    File(filesDir, "frame_dump.ppm").outputStream().use { out ->
                        val header = "P6" + "\n" + w + " " + h + "\n" + "255" + "\n"
                        out.write(header.toByteArray())
                        val rgb = ByteArray(w * h * 3)
                        var i = 0
                        for (p in argb) {
                            rgb[i++] = (p shr 16 and 0xFF).toByte()
                            rgb[i++] = (p shr 8 and 0xFF).toByte()
                            rgb[i++] = (p and 0xFF).toByte()
                        }
                        out.write(rgb)
                    }
                }
            }
            val api = engine ?: return
            val payload = yBytes.size + uv.size
            if (payload > 700_000) {
                runCatching {
                    File(filesDir, "last_error.txt").writeText(
                        "frame too large for binder: ${w}x${h} payload=$payload"
                    )
                }
                return
            }
            Trace.beginSection("fg_yuv")
            val s = seq.incrementAndGet()
            val captureMs = SystemClock.elapsedRealtime()

            Trace.endSection()
            Trace.beginSection("fg_binder")
            if (serialCapture) {
                val latch = CountDownLatch(1)
                frameLatch = latch
                api.analyze(
                    yBytes, uv, w, h, yRow, cw, uSize,
                    proxy.imageInfo.rotationDegrees, s, captureMs
                )
                latch.await(600, TimeUnit.MILLISECONDS)
                frameLatch = null
            } else {
                api.analyze(
                    yBytes, uv, w, h, yRow, cw, uSize,
                    proxy.imageInfo.rotationDegrees, s, captureMs
                )
            }
            Trace.endSection()
        } catch (t: Throwable) {
            Log.e(TAG, "帧处理异常", t)
            runCatching {
                File(filesDir, "last_error.txt").writeText(
                    "analyzer: " + t.stackTraceToString()
                )
            }
            runCatching { binding.statsText.text = "frame error: " + t.message }
        } finally {
            proxy.close()
        }
    }

    private fun copyPlane(plane: android.media.Image.Plane, dst: ByteArray, offset: Int, cw: Int, ch: Int) {
        val buf = plane.buffer
        val ps = plane.pixelStride
        val rs = plane.rowStride
        val lim = buf.limit()
        for (r in 0 until ch) {
            val base = r * rs
            for (c in 0 until cw) {
                val idx = base + c * ps
                dst[offset + r * cw + c] = if (idx < lim) buf.get(idx) else 0
            }
        }
    }

    private fun onResult(r: FaceResult) {
        frameCount++
        if (r.detMs < 0f) dropCount++
        writeCsv(r)
        frameLatch?.countDown()

        if (frameCount % 5 == 0) refreshStatus(r)
        if (r.faces.isNotEmpty()) {
            collectForRegister(r.faces)
            binding.overlay.labels = r.faces.map { labelFor(it) }
            binding.overlay.setFaces(r.faces, r.frameWidth, r.frameHeight)
        } else if (regName != null || r.detMs < 0f) {
            // 丢帧或没脸时保留上一次的框，避免闪烁；注册中不清空
        } else {
            binding.overlay.labels = emptyList()
            binding.overlay.setFaces(emptyList(), r.frameWidth, r.frameHeight)
        }
    }

    /** 状态页：只把三处指标汇总成快照再渲染，后续换 UI 不用改采集逻辑。 */
    private fun refreshStatus(r: FaceResult) {
        val json = runCatching { engine?.statsJson() ?: "" }.getOrDefault("")
        val s = EngineStats.parse(json)
        val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1)
        val snap = StatusSnapshot(
            uiPid = Process.myPid(),
            enginePid = s?.pid ?: -1,
            dual = dual,
            conn = if (dual) conn else Conn.CONNECTED,
            stats = s,
            ipc = engine?.ipc ?: IpcStats(),
            frames = frameCount.toLong(),
            drops = dropCount.toLong(),
            fps = frameCount * 1000.0 / elapsed,
            lastE2eMs = if (r.detMs < 0f) 0L else r.endMs - r.captureMs,
            lastDetMs = r.detMs,
            lastPostMs = r.postMs,
            lastWorker = r.workerId
        )
        lastStats = json
        val dropPct = if (frameCount > 0) dropCount * 100.0 / frameCount else 0.0
        binding.tvLatency.text = if (snap.lastE2eMs > 0) snap.lastE2eMs.toString() else "--"
        binding.tvFps.text = String.format("%.1f", snap.fps)
        binding.tvQueue.text = "${s?.queue ?: 0}/${if (queueCap == 0) "∞" else queueCap}"
        binding.tvHint.text = "P50 ${s?.p50 ?: 0} · P95 ${s?.p95 ?: 0}"
        binding.chipConn.text = buildString {
            append(if (dual) "● 双进程" else "● 单进程")
            if (dual) append(" · engine ").append(s?.pid ?: "-")
        }
        binding.chipConn.setTextColor(
            ContextCompat.getColor(this, if (conn == Conn.CONNECTED) R.color.fg_ok else R.color.fg_warn)
        )
        binding.chipPerf.text = String.format("%.1f FPS · %d ms", snap.fps, snap.lastE2eMs)
        binding.statsText.text = String.format(
            "在途 %d · 许可 %d · 丢弃 %.1f%% · IPC %d 次 %.2fms · cpu %ds",
            s?.inflight ?: 0, s?.permits ?: -1, dropPct,
            engine?.ipc?.requests ?: 0, engine?.ipc?.avgMs() ?: 0.0, (s?.cpuMs ?: 0L) / 1000
        )
        if (frameCount > 0) binding.emptyHint.visibility = android.view.View.GONE
    }

    private fun openCsv() {
        try {
            val dir = getExternalFilesDir("csv") ?: filesDir
            if (!dir.exists()) dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val f = File(dir, "run_${runTag}_$stamp.csv")
            writer = BufferedWriter(FileWriter(f))
            writer?.write("seq,captureMs,enqueueMs,startMs,endMs,detMs,postMs,e2eMs,faces,queue,worker,ipcInMs,err\n")
            writer?.flush()
            Log.i(TAG, "csv=${f.absolutePath}")
        } catch (t: Throwable) {
            Log.e(TAG, "创建 CSV 失败", t)
        }
    }

    private fun writeCsv(r: FaceResult) {
        val w = writer ?: return
        try {
            val e2e = if (r.detMs < 0f) 0L else r.endMs - r.captureMs
            val ipcIn = if (r.enqueueMs > 0 && r.startMs > 0) r.startMs - r.enqueueMs else 0L
            w.write(
                "${r.seq},${r.captureMs},${r.enqueueMs},${r.startMs},${r.endMs}," +
                    "${"%.2f".format(r.detMs)},${"%.2f".format(r.postMs)},$e2e," +
                    "${if (r.detMs < 0f) -1 else r.faces.size},${r.queueDepth},${r.workerId}," +
                    "$ipcIn,${r.err}\n"
            )
            if (frameCount % 10 == 0) w.flush()
        } catch (t: Throwable) {
            Log.w(TAG, "写 CSV 失败", t)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startEverything()
        } else if (requestCode == REQ_CAMERA) {
            Toast.makeText(this, "需要相机权限", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        try {
            writer?.flush(); writer?.close()
        } catch (_: Throwable) {
        }
        if (dual && bound.get()) runCatching { unbindService(connection) }
        engine?.close()
        localCore?.shutdown()
        provider?.unbindAll()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val TAG = "FaceGuard"
        const val BUILD_TAG = "fg-2026-12-01"
        private const val REQ_CAMERA = 1001
    }
}