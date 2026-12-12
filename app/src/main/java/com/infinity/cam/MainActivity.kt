package com.infinity.cam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.media.CamcorderProfile
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.*
import android.widget.*
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : Activity() {
    data class Media(val uri: Uri, val video: Boolean)

    private lateinit var cm: CameraManager
    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    private lateinit var tv: TextureView
    private lateinit var gridView: View
    private lateinit var focusRing: View
    private lateinit var drawer: LinearLayout
    private lateinit var proPanel: LinearLayout
    private lateinit var flashChip: TextView
    private lateinit var proChip: TextView
    private lateinit var thumb: ImageView
    private lateinit var shutterInner: View
    private lateinit var recTv: TextView
    private lateinit var countTv: TextView
    private lateinit var whiteFlash: View
    private lateinit var viewer: FrameLayout
    private lateinit var vImg: ImageView
    private lateinit var vVid: VideoView
    private lateinit var vCount: TextView
    private val modeViews = mutableListOf<TextView>()
    private var zoomSeek: SeekBar? = null

    private var cam: CameraDevice? = null
    private var sess: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var prevSurface: Surface? = null
    private var recorder: MediaRecorder? = null
    private var recFile: File? = null
    private var recording = false
    private var recStart = 0L
    private var opening = false
    private var infoLogged = false
    private var camId = "0"

    private var mode = 1 // 0 video, 1 photo, 2 portrait
    private var fullRes = true; private var raw = true; private var hdr = true; private var ai = true
    private var beauty = false; private var grid = false; private var qr = false
    private var timer = 0; private var flash = 0; private var ratio = 0
    private var pro = false; private var manual = false
    private var zoom = 1f; private var evPct = 50; private var isoPct = 20; private var expPct = 40; private var focusPct = 0
    private var vq = 0; private var vfps = 30
    private var focusRegion: MeteringRectangle? = null
    private var counting = false; private var qrBusy = false
    private var rawImage: Image? = null
    private var rawResult: TotalCaptureResult? = null
    private var items = listOf<Media>(); private var idx = 0; private var vScale = 1f
    private var keyCache: Pair<String, List<String>>? = null
    private val seenErr = HashSet<String>()
    private val errors = StringBuilder()

    private val ui = Handler(Looper.getMainLooper())
    private val bg = Handler(HandlerThread("cam").also { it.start() }.looper)
    private val snd = MediaActionSound()
    private val YEL = Color.parseColor("#FFC107")

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    private fun toast(m: String) = runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() }
    private fun err(m: String) {
        Log.e("InfinityCam", m)
        errors.append(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())).append("  ").append(m).append("\n")
    }
    private fun errOnce(m: String) { if (seenErr.add(m)) err(m) }

    // ================= lifecycle =================
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        cm = getSystemService(CAMERA_SERVICE) as CameraManager
        listOf(MediaActionSound.SHUTTER_CLICK, MediaActionSound.START_VIDEO_RECORDING,
            MediaActionSound.STOP_VIDEO_RECORDING, MediaActionSound.FOCUS_COMPLETE).forEach { snd.load(it) }
        buildUi()
        val p = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) { p += Manifest.permission.READ_MEDIA_IMAGES; p += Manifest.permission.READ_MEDIA_VIDEO }
        else p += Manifest.permission.READ_EXTERNAL_STORAGE
        val need = p.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { openCam(); refreshThumb() }
    override fun onResume() { super.onResume(); if (tv.isAvailable) openCam(); refreshThumb(); if (qr) scheduleQr() }
    override fun onPause() { if (recording) stopRecording(false); closeCam(); super.onPause() }
    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        if ((k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) && e.repeatCount == 0) { onShutter(); return true }
        return super.onKeyDown(k, e)
    }
    @Deprecated("back")
    override fun onBackPressed() {
        if (viewer.visibility == View.VISIBLE) closeViewer()
        else if (drawer.visibility == View.VISIBLE) toggleDrawer()
        else super.onBackPressed()
    }

    // ================= UI =================
    private fun chip(t: String, on: Boolean = false, f: (TextView) -> Unit): TextView = TextView(this).apply {
        text = t; textSize = 13f; gravity = Gravity.CENTER; setPadding(dp(12), dp(7), dp(12), dp(7))
        setTextColor(if (on) YEL else Color.WHITE); setOnClickListener { f(this) }
    }
    private fun rounded(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun row(vararg v: View): View = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(this@MainActivity).apply { v.forEach { addView(it) } })
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val w = resources.displayMetrics.widthPixels

        stage = FrameLayout(this)
        tv = TextureView(this)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, a: Int, b: Int) { openCam() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, a: Int, b: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        stage.addView(tv, FrameLayout.LayoutParams(-1, -1))
        gridView = object : View(this) {
            val p = Paint().apply { color = 0x66FFFFFF; strokeWidth = 2f }
            override fun onDraw(c: Canvas) {
                for (i in 1..2) {
                    c.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), p)
                    c.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, p)
                }
            }
        }.apply { visibility = View.GONE }
        stage.addView(gridView, FrameLayout.LayoutParams(-1, -1))
        focusRing = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(2), YEL) }
            alpha = 0f
        }
        stage.addView(focusRing, FrameLayout.LayoutParams(dp(70), dp(70)))
        root.addView(stage, FrameLayout.LayoutParams(w, w * 4 / 3, Gravity.TOP).apply { topMargin = dp(84) })

        // gestures: pinch zoom + tap to focus
        val sgd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { setZoom(zoom * d.scaleFactor); return true }
        })
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean { tapFocus(e.x, e.y); return true }
        })
        tv.setOnTouchListener { _, e -> sgd.onTouchEvent(e); gd.onTouchEvent(e); true }

        // top bar
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(30), dp(8), 0) }
        flashChip = chip("⚡ OFF") { flash = (flash + 1) % 3; refreshUi(); restartPreview() }
        proChip = chip("PRO") { pro = !pro; refreshUi() }
        top.addView(chip("⚙") { showSettings() })
        top.addView(flashChip)
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(chip("⌄") { toggleDrawer() })
        top.addView(proChip)
        root.addView(top, FrameLayout.LayoutParams(-1, dp(84), Gravity.TOP))

        // drawer (animated) - photo options / video resolutions
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(Color.parseColor("#E6101010"), 18); visibility = View.GONE; alpha = 0f
        }
        root.addView(drawer, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(10), dp(84), dp(10), 0) })

        // pro panel
        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rounded(Color.parseColor("#B0101010"), 16); visibility = View.GONE
        }
        root.addView(proPanel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(190)) })
        buildPro()

        recTv = TextView(this).apply {
            setTextColor(Color.parseColor("#FF5252")); textSize = 16f; visibility = View.GONE; gravity = Gravity.CENTER
        }
        root.addView(recTv, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(92) })
        countTv = TextView(this).apply { setTextColor(Color.WHITE); textSize = 96f; gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(countTv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        // bottom
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf("VIDEO", "PHOTO", "PORTRAIT").forEachIndexed { i, m ->
            val t = chip(m) { setMode(i) }; modeViews.add(t); modes.addView(t)
        }
        bottom.addView(modes)
        val row = RelativeLayout(this)
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(Color.DKGRAY, 10)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat()) }
            }
            setOnClickListener { openViewer() }
        }
        row.addView(thumb, RelativeLayout.LayoutParams(dp(54), dp(54)).apply { addRule(RelativeLayout.ALIGN_PARENT_LEFT); addRule(RelativeLayout.CENTER_VERTICAL); leftMargin = dp(30) })
        shutterInner = View(this).apply { background = rounded(Color.WHITE, 30) }
        val ring = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(4), Color.WHITE) }
            addView(shutterInner, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
            setOnClickListener { v -> v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).withEndAction { v.animate().scaleX(1f).scaleY(1f).setDuration(120) }; onShutter() }
        }
        row.addView(ring, RelativeLayout.LayoutParams(dp(78), dp(78)).apply { addRule(RelativeLayout.CENTER_IN_PARENT) })
        row.addView(chip("⟲") { switchCam(if (camId == "1") "0" else "1") }.apply { textSize = 28f },
            RelativeLayout.LayoutParams(-2, -2).apply { addRule(RelativeLayout.ALIGN_PARENT_RIGHT); addRule(RelativeLayout.CENTER_VERTICAL); rightMargin = dp(30) })
        bottom.addView(row, LinearLayout.LayoutParams(-1, dp(100)))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(24) })

        whiteFlash = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f; isClickable = false }
        root.addView(whiteFlash, FrameLayout.LayoutParams(-1, -1))
        buildViewer()
        setContentView(root)
        modeViews.forEachIndexed { k, t -> t.setTextColor(if (k == mode) YEL else Color.WHITE) }
        buildDrawer(); refreshUi()
    }

    private fun refreshUi() = runOnUiThread {
        flashChip.text = "⚡ " + listOf("OFF", "AUTO", "ON")[flash]
        flashChip.setTextColor(if (flash > 0) YEL else Color.WHITE)
        proChip.setTextColor(if (pro) YEL else Color.WHITE)
        proPanel.visibility = if (pro) View.VISIBLE else View.GONE
        shutterInner.background = rounded(if (mode == 0) Color.parseColor("#FF3B30") else Color.WHITE, 30)
        gridView.visibility = if (grid) View.VISIBLE else View.GONE
    }

    private fun toggleDrawer() {
        if (drawer.visibility == View.VISIBLE) {
            drawer.animate().alpha(0f).translationY(-dp(30).toFloat()).setDuration(180).withEndAction { drawer.visibility = View.GONE }
        } else {
            buildDrawer(); drawer.visibility = View.VISIBLE; drawer.alpha = 0f; drawer.translationY = -dp(30).toFloat()
            drawer.animate().alpha(1f).translationY(0f).setDuration(220)
        }
    }

    private fun videoQualities(): List<Pair<Int, String>> {
        val id = camId.toIntOrNull() ?: 0
        return listOf(CamcorderProfile.QUALITY_2160P to "4K", CamcorderProfile.QUALITY_1080P to "1080p",
            CamcorderProfile.QUALITY_720P to "720p", CamcorderProfile.QUALITY_480P to "480p")
            .filter { try { CamcorderProfile.hasProfile(id, it.first) } catch (e: Exception) { false } }
    }

    private fun buildDrawer() {
        drawer.removeAllViews()
        if (mode == 0) {
            val qs = videoQualities()
            if (vq >= qs.size) vq = 0
            drawer.addView(row(*qs.mapIndexed { i, q -> chip(q.second, i == vq) { vq = i; buildDrawer(); startSession() } }.toTypedArray()))
            drawer.addView(row(
                chip("30 fps", vfps == 30) { vfps = 30; buildDrawer(); startSession() },
                chip("60 fps", vfps == 60) { vfps = 60; buildDrawer(); startSession() }))
        } else {
            drawer.addView(row(
                chip("48MP", fullRes) { fullRes = !fullRes; buildDrawer(); startSession() },
                chip("RAW", raw) { raw = !raw; buildDrawer(); startSession() },
                chip("HDR", hdr) { hdr = !hdr; buildDrawer(); restartPreview() },
                chip("AI+", ai) { ai = !ai; buildDrawer(); restartPreview() },
                chip("BEAUTY", beauty) { beauty = !beauty; buildDrawer(); restartPreview() }))
            drawer.addView(row(
                chip(listOf("4:3", "16:9", "1:1")[ratio]) { ratio = (ratio + 1) % 3; buildDrawer(); startSession() },
                chip("⏱ " + (if (timer == 0) "OFF" else "${timer}s"), timer > 0) { timer = when (timer) { 0 -> 3; 3 -> 5; 5 -> 10; else -> 0 }; buildDrawer() },
                chip("GRID", grid) { grid = !grid; buildDrawer(); refreshUi() },
                chip("QR", qr) { qr = !qr; buildDrawer(); if (qr) scheduleQr() }))
        }
    }

    private fun setMode(i: Int) {
        if (recording || i == mode) return
        val old = mode; mode = i
        beauty = i == 2
        modeViews.forEachIndexed { k, t -> t.setTextColor(if (k == i) YEL else Color.WHITE) }
        refreshUi(); buildDrawer()
        if ((old == 0) != (i == 0)) startSession() else restartPreview()
    }

    // ---- Pro panel (zoom, EV, ISO, shutter, focus, camera IDs) ----
    private fun seek(label: String, init: Int, f: (Int) -> Unit): Pair<View, SeekBar> {
        val l = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        l.addView(TextView(this).apply { text = label; setTextColor(Color.WHITE); textSize = 12f }, LinearLayout.LayoutParams(dp(64), -2))
        val sb = SeekBar(this).apply {
            max = 100; progress = init
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) { f(p); restartPreview() } }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        l.addView(sb, LinearLayout.LayoutParams(0, -2, 1f))
        return l to sb
    }

    private fun buildPro() {
        val ids = LinearLayout(this)
        ids.addView(TextView(this).apply { text = "ID  "; setTextColor(Color.GRAY) })
        allIds().forEach { id -> ids.addView(chip(id) { switchCam(id) }) }
        ids.addView(chip("KEYS") { showKeys() })
        ids.addView(chip("MANUAL", false) { t -> manual = !manual; t.setTextColor(if (manual) YEL else Color.WHITE); restartPreview() })
        proPanel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(ids) })
        val z = seek("ZOOM", 0) { p -> val (a, b) = zoomRange(); setZoom(a * Math.pow((b / a).toDouble(), p / 100.0).toFloat(), false) }
        zoomSeek = z.second
        proPanel.addView(z.first)
        proPanel.addView(seek("EV", evPct) { evPct = it }.first)
        proPanel.addView(seek("ISO", isoPct) { isoPct = it }.first)
        proPanel.addView(seek("SHUTTER", expPct) { expPct = it }.first)
        proPanel.addView(seek("FOCUS", focusPct) { focusPct = it }.first)
    }

    private fun allIds(): List<String> {
        val s = linkedSetOf<String>(); s += cm.cameraIdList
        for (i in 0..40) try { cm.getCameraCharacteristics(i.toString()); s += i.toString() } catch (_: Exception) {}
        for (id in cm.cameraIdList) try { s += cm.getCameraCharacteristics(id).physicalCameraIds } catch (_: Exception) {}
        return s.toList()
    }

    private fun zoomRange(): Pair<Float, Float> {
        if (Build.VERSION.SDK_INT >= 30) try {
            val r = chars().get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (r != null) return r.lower to r.upper
        } catch (_: Exception) {}
        return 1f to 1f
    }
    private fun setZoom(z: Float, syncSeek: Boolean = true) {
        val (a, b) = zoomRange(); zoom = z.coerceIn(a, b)
        if (syncSeek && b > a) { val p = (Math.log((zoom / a).toDouble()) / Math.log((b / a).toDouble()) * 100).toInt(); runOnUiThread { zoomSeek?.progress = p } }
        restartPreview()
    }

    // ---- settings / logs (errors live here, not on the main screen) ----
    private fun showSettings() {
        val opts = arrayOf("Logs / Errors", "Vendor keys", "Open ROM camera (MIUI)")
        AlertDialog.Builder(this).setTitle("Settings").setItems(opts) { _, i ->
            when (i) {
                0 -> dialog("Logs / Errors", if (errors.isEmpty()) "No errors" else errors.toString())
                1 -> showKeys()
                2 -> try {
                    val it = packageManager.getLaunchIntentForPackage("com.android.camera") ?: Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    startActivity(it)
                } catch (e: Exception) { err("rom camera: $e"); toast("Not available") }
            }
        }.show()
    }
    private fun showKeys() = try {
        val k = chars().availableCaptureRequestKeys.map { it.name }.filter { it.contains("xiaomi", true) || it.contains("mtk", true) }
        dialog("Vendor keys (cam $camId)", k.sorted().joinToString("\n").ifEmpty { "none exposed" })
    } catch (e: Exception) { err("keys: $e") }
    private fun dialog(t: String, m: String) = runOnUiThread {
        val v = TextView(this).apply { text = m; textSize = 12f; setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle(t).setView(ScrollView(this).apply { addView(v) }).setPositiveButton("OK", null).show()
    }

    // ================= Camera =================
    private fun chars() = cm.getCameraCharacteristics(camId)
    private fun hasPerm(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun closeCam() {
        try { sess?.close(); cam?.close(); jpegReader?.close(); rawReader?.close(); rawImage?.close(); recorder?.release() } catch (_: Exception) {}
        sess = null; cam = null; recorder = null; rawImage = null; rawResult = null
    }
    private fun switchCam(id: String) { camId = id; keyCache = null; closeCam(); openCam() }

    private fun openCam() {
        if (!hasPerm(Manifest.permission.CAMERA) || !tv.isAvailable) return
        if (opening || cam != null) return
        opening = true; infoLogged = false
        try {
            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) { opening = false; cam = c; startSession() }
                override fun onDisconnected(c: CameraDevice) { opening = false; c.close(); if (cam === c) cam = null }
                override fun onError(c: CameraDevice, e: Int) { opening = false; c.close(); if (cam === c) cam = null; err("open $camId error $e") }
            }, bg)
        } catch (e: Exception) { opening = false; err("open $camId: $e") }
    }

    private fun applyAspect(pv: Size) = runOnUiThread {
        val w = resources.displayMetrics.widthPixels
        stage.layoutParams = FrameLayout.LayoutParams(w, w * pv.width / pv.height, Gravity.TOP).apply { topMargin = dp(84) }
    }
    private fun area(s: Size) = s.width.toLong() * s.height

    private fun startSession() {
        val c = cam ?: return
        try {
            sess?.close(); sess = null
            val ch = chars()
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            val st = tv.surfaceTexture ?: return
            val outs = mutableListOf<Surface>()
            if (mode == 0) {
                val qs = videoQualities(); if (qs.isEmpty()) { err("no video profile for cam $camId"); return }
                if (vq >= qs.size) vq = 0
                val p = CamcorderProfile.get(camId.toIntOrNull() ?: 0, qs[vq].first)
                val pv = map.getOutputSizes(SurfaceTexture::class.java)
                    .filter { it.width * p.videoFrameHeight == it.height * p.videoFrameWidth && it.width <= 1920 }
                    .maxByOrNull { it.width } ?: Size(1280, 720)
                st.setDefaultBufferSize(pv.width, pv.height); applyAspect(pv)
                prevSurface = Surface(st); outs += prevSurface!!
                prepRecorder(p); outs += recorder!!.surface
                jpegReader?.close(); jpegReader = null; rawReader?.close(); rawReader = null
            } else {
                recorder?.release(); recorder = null
                val jpegs = map.getOutputSizes(ImageFormat.JPEG).toList()
                if (!infoLogged) { infoLogged = true; err("INFO cam $camId JPEG sizes: " + jpegs.joinToString { "${it.width}x${it.height}" }) }
                val rw = if (ratio == 1) 16 else if (ratio == 2) 1 else 4
                val rh = if (ratio == 1) 9 else if (ratio == 2) 1 else 3
                val cs = if (fullRes && ratio == 0) Size(8000, 6000)
                    else jpegs.filter { it.width * rh == it.height * rw }.maxByOrNull { area(it) } ?: jpegs.maxByOrNull { area(it) }!!
                val pv = map.getOutputSizes(SurfaceTexture::class.java).filter { it.width * rh == it.height * rw && it.width <= 1920 }
                    .maxByOrNull { it.width } ?: Size(1280, 960)
                st.setDefaultBufferSize(pv.width, pv.height); applyAspect(pv)
                prevSurface = Surface(st); outs += prevSurface!!
                jpegReader?.close()
                jpegReader = ImageReader.newInstance(cs.width, cs.height, ImageFormat.JPEG, 2).also { it.setOnImageAvailableListener({ r -> saveJpeg(r) }, bg) }
                outs += jpegReader!!.surface
                rawReader?.close(); rawReader = null
                if (raw) {
                    val hasRaw = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
                    val rs = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { area(it) }
                    if (hasRaw && rs != null) {
                        rawReader = ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, 2).also { it.setOnImageAvailableListener({ r -> onRaw(r) }, bg) }
                        outs += rawReader!!.surface
                    } else errOnce("RAW_SENSOR not exposed by HAL for cam $camId")
                }
            }
            c.createCaptureSession(outs, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { sess = s; restartPreview() }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    err("configure failed (mode=$mode fullRes=$fullRes raw=$raw cam=$camId)")
                    if (mode != 0) {
                        if (rawReader != null) raw = false else if (fullRes) fullRes = false else return
                        runOnUiThread { buildDrawer() }; startSession()
                    }
                }
            }, bg)
        } catch (e: Exception) { err("session: $e") }
    }

    private fun prepRecorder(p: CamcorderProfile) {
        recorder?.release()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        val audio = hasPerm(Manifest.permission.RECORD_AUDIO)
        recFile = File(cacheDir, "rec_${System.nanoTime()}.mp4")
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setOutputFile(recFile!!.absolutePath)
        r.setVideoEncodingBitRate(if (vfps == 60) p.videoBitRate * 2 else p.videoBitRate)
        r.setVideoFrameRate(vfps)
        r.setVideoSize(p.videoFrameWidth, p.videoFrameHeight)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (audio) { r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); r.setAudioEncodingBitRate(p.audioBitRate); r.setAudioSamplingRate(p.audioSampleRate) }
        r.setOrientationHint(chars().get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
        r.prepare(); recorder = r
    }

    // ---- vendor keys (found by name from the HAL) ----
    private fun keyNames(): List<String> {
        keyCache?.let { if (it.first == camId) return it.second }
        val l = chars().availableCaptureRequestKeys.map { it.name }; keyCache = camId to l; return l
    }
    private fun vset(b: CaptureRequest.Builder, suffix: String, v: Any) {
        try {
            val n = keyNames().firstOrNull { it.endsWith(".$suffix") } ?: "xiaomi.$suffix"
            when (v) {
                is Byte -> b.set(CaptureRequest.Key(n, Byte::class.java), v)
                is Int -> b.set(CaptureRequest.Key(n, Int::class.java), v)
            }
        } catch (e: Exception) { errOnce("vendor key $suffix: ${e.message}") }
    }

    private fun common(b: CaptureRequest.Builder, still: Boolean) {
        val ch = chars()
        if (Build.VERSION.SDK_INT >= 30) ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.coerceIn(it.lower, it.upper)) }
        focusRegion?.let { b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)); b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it)) }
        val minFd = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (manual && minFd > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, minFd * focusPct / 100f)
        } else b.set(CaptureRequest.CONTROL_AF_MODE, if (mode == 0) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        val sr = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE); val er = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        if (manual && sr != null && er != null) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, sr.lower + (sr.upper - sr.lower) * isoPct / 100)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ((500_000.0 * Math.pow(2.0, expPct / 10.0)).toLong()).coerceIn(er.lower, er.upper))
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, if (still && flash == 1) CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                else if (still && flash == 2) CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH else CaptureRequest.CONTROL_AE_MODE_ON)
            ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { r ->
                val e = (evPct - 50) / 50f; b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (if (e >= 0) e * r.upper else -e * r.lower).toInt())
            }
            if (mode != 0 && hdr && ch.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)?.contains(CameraMetadata.CONTROL_SCENE_MODE_HDR) == true) {
                b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
                b.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_HDR)
            }
        }
        if (!still && flash == 2) b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        if (still && ai) { b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY); b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY) }
        if (mode == 0 && vfps == 60) {
            val fr = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            if (fr?.contains(Range(60, 60)) == true) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(60, 60)) else errOnce("60fps range not available")
        }
        vset(b, "hdr.enabled", (if (hdr) 1 else 0).toByte())
        vset(b, "mfnr.enabled", (if (ai) 1 else 0).toByte())
        vset(b, "swmf.enabled", (if (ai) 1 else 0).toByte())
        vset(b, "depurple.enabled", (if (ai) 1 else 0).toByte())
        if (beauty) { vset(b, "beauty.skinSmoothRatio", 40); vset(b, "beauty.slimFaceRatio", 20); vset(b, "beauty.enlargeEyeRatio", 20) }
    }

    private fun restartPreview() {
        val c = cam ?: return; val s = sess ?: return; val ps = prevSurface ?: return
        try {
            val b = c.createCaptureRequest(if (recording) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps); if (recording) recorder?.let { b.addTarget(it.surface) }
            common(b, false); s.setRepeatingRequest(b.build(), null, bg)
        } catch (e: Exception) { errOnce("preview: $e") }
    }

    private fun tapFocus(x: Float, y: Float) {
        runOnUiThread {
            focusRing.translationX = x - dp(35); focusRing.translationY = y - dp(35)
            focusRing.scaleX = 1.4f; focusRing.scaleY = 1.4f; focusRing.alpha = 1f
            focusRing.animate().scaleX(1f).scaleY(1f).setDuration(250).withEndAction { focusRing.animate().alpha(0f).setStartDelay(600).setDuration(300) }
        }
        try {
            val ch = chars(); val act = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
            val so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val nx = x / tv.width; val ny = y / tv.height
            val (sx, sy) = if (so == 90) ny to (1 - nx) else if (so == 270) (1 - ny) to nx else nx to ny
            val cx = (act.left + sx * act.width()).toInt(); val cy = (act.top + sy * act.height()).toInt(); val h = act.width() / 12
            focusRegion = MeteringRectangle(Rect((cx - h).coerceAtLeast(act.left), (cy - h).coerceAtLeast(act.top), (cx + h).coerceAtMost(act.right - 1), (cy + h).coerceAtMost(act.bottom - 1)), 1000)
            val c = cam ?: return; val s = sess ?: return; val ps = prevSurface ?: return
            val b = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); b.addTarget(ps); common(b, false)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), null, bg); restartPreview(); snd.play(MediaActionSound.FOCUS_COMPLETE)
        } catch (e: Exception) { errOnce("focus: $e") }
    }

    // ================= shutter / capture / video =================
    private fun onShutter() {
        if (viewer.visibility == View.VISIBLE || counting) return
        if (mode == 0) { if (recording) stopRecording(true) else startRecording(); return }
        if (timer == 0) { capture(); return }
        var n = timer; counting = true
        val r = object : Runnable {
            override fun run() {
                if (n > 0) {
                    countTv.text = "$n"; countTv.visibility = View.VISIBLE; countTv.scaleX = 1.6f; countTv.scaleY = 1.6f; countTv.alpha = 1f
                    countTv.animate().scaleX(1f).scaleY(1f).alpha(0.4f).setDuration(900); n--; ui.postDelayed(this, 1000)
                } else { countTv.visibility = View.GONE; counting = false; capture() }
            }
        }
        ui.post(r)
    }

    private fun capture() {
        val c = cam ?: return; val s = sess ?: return; val jr = jpegReader ?: return
        try {
            val b = c.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE); b.addTarget(jr.surface); rawReader?.let { b.addTarget(it.surface) }
            common(b, true)
            b.set(CaptureRequest.JPEG_ORIENTATION, chars().get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
            b.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            if (fullRes && ratio == 0) { vset(b, "superResolution.enabled", 1.toByte()); vset(b, "remosaic.enabled", 1.toByte()) }
            snd.play(MediaActionSound.SHUTTER_CLICK)
            runOnUiThread { whiteFlash.alpha = 0.7f; whiteFlash.animate().alpha(0f).setDuration(160) }
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(se: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) { rawResult = res; tryDng() }
                override fun onCaptureFailed(se: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) { err("capture failed reason=${f.reason}") }
            }, bg)
        } catch (e: Exception) { err("capture: $e") }
    }

    private fun insertMedia(name: String, mime: String, video: Boolean): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Camera")
        }
        return contentResolver.insert(if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
    }

    private fun saveJpeg(r: ImageReader) {
        try {
            val img = r.acquireLatestImage() ?: return
            val buf = img.planes[0].buffer; val bytes = ByteArray(buf.remaining()); buf.get(bytes)
            val w = img.width; val h = img.height; img.close()
            val uri = insertMedia("IMG_${stamp()}.jpg", "image/jpeg", false)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            toast("Saved ${w}x$h"); refreshThumb()
        } catch (e: Exception) { err("save: $e") }
    }

    private fun onRaw(r: ImageReader) { try { rawImage?.close(); rawImage = r.acquireNextImage(); tryDng() } catch (e: Exception) { err("raw: $e") } }
    @Synchronized private fun tryDng() {
        val img = rawImage ?: return; val res = rawResult ?: return
        try {
            val uri = insertMedia("IMG_${stamp()}.dng", "image/x-adobe-dng", false)!!
            val dc = DngCreator(chars(), res); dc.setOrientation(6)
            contentResolver.openOutputStream(uri)!!.use { dc.writeImage(it, img) }
            dc.close(); toast("RAW saved")
        } catch (e: Exception) { err("dng: $e") }
        img.close(); rawImage = null; rawResult = null; refreshThumb()
    }

    private fun startRecording() {
        val r = recorder ?: return
        try {
            recording = true; restartPreview(); r.start(); snd.play(MediaActionSound.START_VIDEO_RECORDING)
            recStart = System.currentTimeMillis()
            runOnUiThread { recTv.visibility = View.VISIBLE; shutterInner.animate().scaleX(0.6f).scaleY(0.6f).setDuration(150) }
            val t = object : Runnable { override fun run() {
                if (!recording) return
                val s = (System.currentTimeMillis() - recStart) / 1000
                recTv.text = "● %02d:%02d".format(s / 60, s % 60); ui.postDelayed(this, 500) } }
            ui.post(t)
        } catch (e: Exception) { recording = false; err("record start: $e") }
    }

    private fun stopRecording(restart: Boolean) {
        recording = false
        val f = recFile; val r = recorder
        try { r?.stop() } catch (e: Exception) { err("record stop: $e") }
        try { r?.release() } catch (_: Exception) {}
        recorder = null
        snd.play(MediaActionSound.STOP_VIDEO_RECORDING)
        runOnUiThread { recTv.visibility = View.GONE; shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(150) }
        bg.post {
            try {
                if (f != null && f.exists() && f.length() > 0) {
                    val u = insertMedia("VID_${stamp()}.mp4", "video/mp4", true)!!
                    contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
                    f.delete(); toast("Video saved"); refreshThumb()
                }
            } catch (e: Exception) { err("video save: $e") }
        }
        if (restart) startSession()
    }

    // ================= QR scan =================
    private val qrRun = object : Runnable {
        override fun run() {
            if (!qr) return
            if (mode != 0 && !qrBusy && viewer.visibility != View.VISIBLE && tv.isAvailable && tv.width > 0) {
                val bmp = tv.getBitmap(360, 360 * tv.height / tv.width)
                if (bmp != null) bg.post { decodeQr(bmp) }
            }
            ui.postDelayed(this, 700)
        }
    }
    private fun scheduleQr() { ui.removeCallbacks(qrRun); ui.postDelayed(qrRun, 500) }
    private fun decodeQr(bmp: Bitmap) {
        try {
            val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val bb = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bmp.width, bmp.height, px)))
            val res = MultiFormatReader().decode(bb, mapOf<DecodeHintType, Any>(DecodeHintType.TRY_HARDER to true))
            qrBusy = true
            runOnUiThread {
                val txt = res.text
                val b = AlertDialog.Builder(this).setTitle("QR").setMessage(txt).setNegativeButton("Copy") { _, _ ->
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("qr", txt))
                }.setOnDismissListener { qrBusy = false }
                if (txt.startsWith("http", true)) b.setPositiveButton("Open") { _, _ -> try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(txt))) } catch (_: Exception) {} }
                else b.setPositiveButton("OK", null)
                b.show()
            }
        } catch (_: Exception) {}
    }

    // ================= Gallery (thumbnail + in-app viewer) =================
    private fun queryMedia(): List<Media> {
        val out = mutableListOf<Media>()
        try {
            contentResolver.query(MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (1,3) AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("DCIM/Camera%"), "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.Files.FileColumns._ID} DESC")?.use {
                while (it.moveToNext()) {
                    val id = it.getLong(0); val v = it.getInt(1) == 3
                    out += Media(ContentUris.withAppendedId(if (v) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), v)
                }
            }
        } catch (e: Exception) { err("gallery query: $e") }
        return out
    }
    private fun refreshThumb() = bg.post {
        try {
            val m = queryMedia().firstOrNull() ?: return@post
            val bmp = contentResolver.loadThumbnail(m.uri, Size(200, 200), null)
            runOnUiThread { thumb.setImageBitmap(bmp) }
        } catch (e: Exception) { errOnce("thumb: $e") }
    }

    private fun buildViewer() {
        viewer = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; alpha = 0f }
        vImg = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        vVid = VideoView(this).apply { visibility = View.GONE }
        viewer.addView(vImg, FrameLayout.LayoutParams(-1, -1))
        viewer.addView(vVid, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(30), dp(8), dp(8)); setBackgroundColor(0x66000000) }
        vCount = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        bar.addView(chip("✕") { closeViewer() }); bar.addView(vCount, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(chip("SHARE") { shareCurrent() })
        viewer.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val sgd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                vScale = (vScale * d.scaleFactor).coerceIn(1f, 6f); vImg.scaleX = vScale; vImg.scaleY = vScale; return true
            }
        })
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vScale <= 1.05f && Math.abs(vx) > 800) {
                    val n = if (vx < 0) minOf(idx + 1, items.size - 1) else maxOf(idx - 1, 0)
                    if (n != idx) { idx = n; showItem() }
                }
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (vScale > 1.05f) { vImg.translationX -= dx; vImg.translationY -= dy }; return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                vScale = if (vScale > 1.05f) 1f else 2.5f
                vImg.animate().scaleX(vScale).scaleY(vScale).translationX(0f).translationY(0f).setDuration(200); return true
            }
        })
        viewer.setOnTouchListener { _, e -> sgd.onTouchEvent(e); gd.onTouchEvent(e); true }
        root.addView(viewer, FrameLayout.LayoutParams(-1, -1))
    }

    private fun openViewer() {
        items = queryMedia(); idx = 0
        if (items.isEmpty()) { toast("No photos yet"); return }
        viewer.visibility = View.VISIBLE; viewer.animate().alpha(1f).setDuration(200); showItem()
    }
    private fun closeViewer() {
        vVid.stopPlayback()
        viewer.animate().alpha(0f).setDuration(180).withEndAction { viewer.visibility = View.GONE }
    }
    private fun showItem() {
        val m = items[idx]; val me = idx
        vCount.text = "${idx + 1} / ${items.size}"
        vScale = 1f; vImg.scaleX = 1f; vImg.scaleY = 1f; vImg.translationX = 0f; vImg.translationY = 0f
        if (m.video) {
            vImg.visibility = View.GONE; vVid.visibility = View.VISIBLE
            vVid.setVideoURI(m.uri); vVid.setOnPreparedListener { it.isLooping = true; vVid.start() }
        } else {
            vVid.stopPlayback(); vVid.visibility = View.GONE; vImg.visibility = View.VISIBLE
            bg.post {
                try {
                    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, m.uri)) { d, info, _ ->
                        d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 2048))
                    }
                    runOnUiThread { if (idx == me) vImg.setImageBitmap(bmp) }
                } catch (e: Exception) { err("view: $e") }
            }
        }
    }
    private fun shareCurrent() {
        val m = items.getOrNull(idx) ?: return
        val i = Intent(Intent.ACTION_SEND).apply { type = if (m.video) "video/*" else "image/*"; putExtra(Intent.EXTRA_STREAM, m.uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        startActivity(Intent.createChooser(i, "Share"))
    }
}
