package com.infinity.cam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.*
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : Activity() {
    private lateinit var cm: CameraManager
    private lateinit var tv: TextureView
    private var cam: CameraDevice? = null
    private var sess: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var prevSurface: Surface? = null
    private var camId = "0"
    private var fullRes = false
    private var hdr = true
    private var beauty = false
    private var pro = false
    private var isoPct = 20
    private var expPct = 40
    private val errors = StringBuilder()
    private val bg = Handler(HandlerThread("cam").also { it.start() }.looper)
    private lateinit var proPanel: LinearLayout
    private lateinit var chipHdr: TextView
    private lateinit var chipRes: TextView
    private lateinit var chipBeauty: TextView
    private val modeViews = mutableListOf<TextView>()
    private val YEL = Color.parseColor("#FFC107")

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun err(m: String) {
        Log.e("InfinityCam", m)
        errors.append(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())).append("  ").append(m).append("\n")
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        cm = getSystemService(CAMERA_SERVICE) as CameraManager
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { openCam() }
    override fun onResume() { super.onResume(); if (tv.isAvailable) openCam() }
    override fun onPause() { closeCam(); super.onPause() }

    // ---------- UI (Xiaomi-style layout) ----------
    private fun chip(t: String, f: (TextView) -> Unit): TextView = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6)); setOnClickListener { f(this) }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val w = resources.displayMetrics.widthPixels
        tv = TextureView(this)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, a: Int, b: Int) { openCam() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, a: Int, b: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        root.addView(tv, FrameLayout.LayoutParams(w, w * 4 / 3, Gravity.TOP).apply { topMargin = dp(84) })

        // top bar
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(30), dp(8), 0) }
        chipHdr = chip("HDR") { hdr = !hdr; refreshUi(); restartPreview() }
        chipRes = chip("48MP") { fullRes = !fullRes; refreshUi(); startSession() }
        chipBeauty = chip("BEAUTY") { beauty = !beauty; refreshUi(); restartPreview() }
        val gear = chip("⚙") { showLog() }
        val sp = { View(this) }
        top.addView(gear); top.addView(sp(), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(chipHdr); top.addView(chipBeauty); top.addView(chipRes)
        root.addView(top, FrameLayout.LayoutParams(-1, dp(84), Gravity.TOP))

        // pro panel
        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply { setColor(Color.parseColor("#B0101010")); cornerRadius = dp(16).toFloat() }
            visibility = View.GONE
        }
        root.addView(proPanel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(190)) })
        buildPro()

        // bottom: modes + shutter
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf("PORTRAIT", "PHOTO", "PRO").forEachIndexed { i, m ->
            val t = chip(m) { setMode(i) }.apply { textSize = 13f }
            modeViews.add(t); modes.addView(t)
        }
        bottom.addView(modes)
        val row = RelativeLayout(this)
        val shutter = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(dp(4), Color.BLACK) }
            setOnClickListener { capture() }
        }
        val ring = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(4), Color.WHITE) }
            addView(shutter, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        }
        row.addView(ring, RelativeLayout.LayoutParams(dp(78), dp(78)).apply { addRule(RelativeLayout.CENTER_IN_PARENT) })
        val flip = chip("⟲") { camId = if (camId == "1") "0" else "1"; openCam() }.apply { textSize = 28f }
        row.addView(flip, RelativeLayout.LayoutParams(-2, -2).apply { addRule(RelativeLayout.ALIGN_PARENT_RIGHT); addRule(RelativeLayout.CENTER_VERTICAL); rightMargin = dp(30) })
        bottom.addView(row, LinearLayout.LayoutParams(-1, dp(100)))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(24) })
        setContentView(root)
        setMode(1)
    }

    private fun setMode(i: Int) {
        pro = i == 2; beauty = i == 0
        modeViews.forEachIndexed { k, t -> t.setTextColor(if (k == i) YEL else Color.WHITE) }
        refreshUi(); restartPreview()
    }

    private fun refreshUi() = runOnUiThread {
        chipHdr.setTextColor(if (hdr) YEL else Color.WHITE)
        chipRes.setTextColor(if (fullRes) YEL else Color.WHITE)
        chipBeauty.setTextColor(if (beauty) YEL else Color.WHITE)
        proPanel.visibility = if (pro) View.VISIBLE else View.GONE
    }

    private fun seek(label: String, init: Int, f: (Int) -> Unit): View {
        val l = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        l.addView(TextView(this).apply { text = label; setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(dp(60), -2))
        l.addView(SeekBar(this).apply {
            max = 100; progress = init
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) { f(p); restartPreview() } }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        return l
    }

    private fun buildPro() {
        // Camera IDs live ONLY in the Pro panel
        val hs = HorizontalScrollView(this); val ids = LinearLayout(this)
        ids.addView(TextView(this).apply { text = "ID  "; setTextColor(Color.GRAY) })
        allIds().forEach { id -> ids.addView(chip(id) { camId = id; openCam() }) }
        ids.addView(chip("KEYS") { showKeys() })
        hs.addView(ids); proPanel.addView(hs)
        proPanel.addView(seek("ISO", isoPct) { isoPct = it })
        proPanel.addView(seek("SHUTTER", expPct) { expPct = it })
    }

    private fun allIds(): List<String> {
        val s = linkedSetOf<String>(); s += cm.cameraIdList
        for (i in 0..40) try { cm.getCameraCharacteristics(i.toString()); s += i.toString() } catch (_: Exception) {}
        for (id in cm.cameraIdList) try { s += cm.getCameraCharacteristics(id).physicalCameraIds } catch (_: Exception) {}
        return s.toList()
    }

    // errors live in Settings dialog, not on the main screen
    private fun showLog() = dialog("Logs / Errors", if (errors.isEmpty()) "No errors" else errors.toString())
    private fun showKeys() {
        try {
            val k = chars().availableCaptureRequestKeys.map { it.name }.filter { it.contains("xiaomi", true) || it.contains("mtk", true) }
            dialog("Vendor keys (cam $camId)", k.sorted().joinToString("\n").ifEmpty { "none exposed" })
        } catch (e: Exception) { err("keys: $e") }
    }
    private fun dialog(t: String, m: String) = runOnUiThread {
        val tvw = TextView(this).apply { text = m; textSize = 12f; setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle(t).setView(ScrollView(this).apply { addView(tvw) }).setPositiveButton("OK", null).show()
    }

    // ---------- Camera ----------
    private fun chars() = cm.getCameraCharacteristics(camId)

    private fun closeCam() { try { sess?.close(); cam?.close(); reader?.close() } catch (_: Exception) {}; sess = null; cam = null }

    private fun openCam() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED || !tv.isAvailable) return
        closeCam()
        try {
            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) { cam = c; startSession() }
                override fun onDisconnected(c: CameraDevice) { c.close() }
                override fun onError(c: CameraDevice, e: Int) { c.close(); err("open $camId error $e") }
            }, bg)
        } catch (e: Exception) { err("open $camId: $e") }
    }

    private fun startSession() {
        val c = cam ?: return
        try {
            sess?.close()
            val map = chars().get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            val pv = map.getOutputSizes(SurfaceTexture::class.java).filter { it.width * 3 == it.height * 4 && it.width <= 1920 }
                .maxByOrNull { it.width } ?: Size(1280, 960)
            val st = tv.surfaceTexture!!; st.setDefaultBufferSize(pv.width, pv.height)
            prevSurface = Surface(st)
            val cs = if (fullRes) Size(8000, 6000) else map.getOutputSizes(ImageFormat.JPEG).maxByOrNull { it.width.toLong() * it.height }!!
            reader?.close()
            reader = ImageReader.newInstance(cs.width, cs.height, ImageFormat.JPEG, 2).also { it.setOnImageAvailableListener({ r -> save(r) }, bg) }
            c.createCaptureSession(listOf(prevSurface, reader!!.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { sess = s; restartPreview() }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    err("configure failed for ${cs.width}x${cs.height} (cam $camId)")
                    if (fullRes) { fullRes = false; refreshUi(); startSession() }
                }
            }, bg)
        } catch (e: Exception) { err("session: $e") }
    }

    private fun vset(b: CaptureRequest.Builder, suffix: String, v: Any) {
        try {
            val n = chars().availableCaptureRequestKeys.firstOrNull { it.name.endsWith(".$suffix") }?.name ?: "xiaomi.$suffix"
            when (v) {
                is Byte -> b.set(CaptureRequest.Key(n, Byte::class.java), v)
                is Int -> b.set(CaptureRequest.Key(n, Int::class.java), v)
            }
        } catch (e: Exception) { err("vendor key $suffix: ${e.message}") }
    }

    private fun common(b: CaptureRequest.Builder) {
        val ch = chars()
        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        if (pro) {
            val r = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val er = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            if (r != null && er != null) {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, r.lower + (r.upper - r.lower) * isoPct / 100)
                val ns = (500_000.0 * Math.pow(2.0, expPct / 10.0)).toLong()
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ns.coerceIn(er.lower, er.upper))
            }
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            val sm = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
            if (hdr && sm?.contains(CameraMetadata.CONTROL_SCENE_MODE_HDR) == true) {
                b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
                b.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_HDR)
            }
        }
        vset(b, "hdr.enabled", (if (hdr) 1 else 0).toByte())
        vset(b, "mfnr.enabled", 1.toByte())
        if (beauty) { vset(b, "beauty.skinSmoothRatio", 40); vset(b, "beauty.slimFaceRatio", 20); vset(b, "beauty.enlargeEyeRatio", 20) }
    }

    private fun restartPreview() {
        val c = cam ?: return; val s = sess ?: return; val ps = prevSurface ?: return
        try {
            val b = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); b.addTarget(ps); common(b)
            s.setRepeatingRequest(b.build(), null, bg)
        } catch (e: Exception) { err("preview: $e") }
    }

    private fun capture() {
        val c = cam ?: return; val s = sess ?: return; val rd = reader ?: return
        try {
            val b = c.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE); b.addTarget(rd.surface); common(b)
            b.set(CaptureRequest.JPEG_ORIENTATION, chars().get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
            b.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            if (fullRes) { vset(b, "superResolution.enabled", 1.toByte()); vset(b, "remosaic.enabled", 1.toByte()) }
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(se: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) { err("capture failed reason=${f.reason}") }
            }, bg)
        } catch (e: Exception) { err("capture: $e") }
    }

    private fun save(r: ImageReader) {
        try {
            val img = r.acquireLatestImage() ?: return
            val buf = img.planes[0].buffer; val bytes = ByteArray(buf.remaining()); buf.get(bytes)
            val (w, h) = img.width to img.height; img.close()
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/InfinityCam")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            runOnUiThread { Toast.makeText(this, "Saved ${w}x$h", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) { err("save: $e") }
    }
}
