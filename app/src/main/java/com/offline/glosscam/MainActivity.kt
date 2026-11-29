package com.offline.glosscam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

class MainActivity : ComponentActivity() {

    private enum class Mode { START, CAMERA, GALLERY }

    private val INTERVAL_MS = 10_000L     // photo every 10 seconds
    private val MAX_DIM     = 1280        // processing / memory cap
    private val MIRROR      = true        // selfie mirror

    private lateinit var startScreen: FrameLayout
    private lateinit var cameraScreen: FrameLayout
    private lateinit var galleryScreen: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var hud: TextView
    private lateinit var counter: TextView
    private lateinit var pager: ViewPager2
    private lateinit var btnStart: Button
    private lateinit var btnDestroy: Button

    private val adapter = PhotoAdapter()
    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var loop: Job? = null
    private var mode = Mode.START
    @Volatile private var busy = false
    private var lastTap = 0L
    private lateinit var camExec: ExecutorService

    private val askPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) enterCamera()
            else toast("Camera permission is required. Nothing else is used.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // no screenshots, no screen recording, blank recents thumbnail
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        startScreen   = findViewById(R.id.startScreen)
        cameraScreen  = findViewById(R.id.cameraScreen)
        galleryScreen = findViewById(R.id.galleryScreen)
        previewView   = findViewById(R.id.preview)
        hud           = findViewById(R.id.hud)
        counter       = findViewById(R.id.counter)
        pager         = findViewById(R.id.pager)
        btnStart      = findViewById(R.id.btnStart)
        btnDestroy    = findViewById(R.id.btnDestroy)

        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        camExec = Executors.newSingleThreadExecutor()

        btnStart.setOnClickListener { enterCamera() }
        btnDestroy.setOnClickListener { destroyEverything(true) }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { setCounter(position) }
        })

        var sx = 0f; var sy = 0f; var st = 0L
        cameraScreen.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.x; sy = e.y; st = SystemClock.uptimeMillis(); true
                }
                MotionEvent.ACTION_UP -> {
                    val mx = e.x - sx
                    val my = e.y - sy
                    val dur = SystemClock.uptimeMillis() - st
                    if (my < -dp(70f) && abs(my) > abs(mx) && dur < 900) {
                        enterGallery()
                    } else if (dur < 220 && abs(mx) < dp(12f) && abs(my) < dp(12f)) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastTap < 320) enterGallery()
                        lastTap = now
                    }
                    v.performClick()
                    true
                }
                else -> true
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (mode) {
                    Mode.GALLERY -> enterCamera()
                    Mode.CAMERA  -> { destroyEverything(false); finish() }
                    Mode.START   -> finish()
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        try { startService(Intent(this, WipeService::class.java)) } catch (t: Throwable) { }
    }

    /** Leaving the app for any reason = instant total wipe. */
    override fun onStop() {
        super.onStop()
        destroyEverything(false)
    }

    override fun onDestroy() {
        destroyEverything(false)
        try { camExec.shutdownNow() } catch (t: Throwable) { }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    // ---------------------------------------------------------------- modes
    private fun enterCamera() {
        if (!hasCam()) { askPermission.launch(Manifest.permission.CAMERA); return }
        mode = Mode.CAMERA
        pager.adapter = null
        startScreen.visibility = View.GONE
        galleryScreen.visibility = View.GONE
        cameraScreen.visibility = View.VISIBLE
        updateHud()
        bindCamera()
        startLoop()
    }

    private fun enterGallery() {
        if (Vault.count == 0) { toast("No photos yet"); return }
        mode = Mode.GALLERY
        loop?.cancel(); loop = null
        try { provider?.unbindAll() } catch (t: Throwable) { }
        capture = null
        cameraScreen.visibility = View.GONE
        startScreen.visibility = View.GONE
        galleryScreen.visibility = View.VISIBLE
        pager.adapter = adapter
        adapter.notifyDataSetChanged()
        pager.setCurrentItem(0, false)
        setCounter(0)
    }

    private fun destroyEverything(showToast: Boolean) {
        loop?.cancel(); loop = null
        try { provider?.unbindAll() } catch (t: Throwable) { }
        capture = null
        busy = false
        galleryScreen.visibility = View.GONE
        cameraScreen.visibility = View.GONE
        pager.adapter = null
        Vault.wipe()
        mode = Mode.START
        startScreen.visibility = View.VISIBLE
        if (showToast) toast("Destroyed. Nothing was ever saved to disk.")
    }

    // ---------------------------------------------------------------- camera
    private fun hasCam(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                if (mode != Mode.CAMERA) return@addListener

                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)

                val strategy = ResolutionStrategy(
                    Size(1280, 960),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
                val selector = ResolutionSelector.Builder()
                    .setResolutionStrategy(strategy)
                    .build()

                val ic = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(selector)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .build()

                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, ic)
                capture = ic
            } catch (t: Throwable) {
                toast("Front camera unavailable on this device")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startLoop() {
        loop?.cancel()
        loop = lifecycleScope.launch {
            while (isActive && mode == Mode.CAMERA) {
                delay(INTERVAL_MS)
                if (mode != Mode.CAMERA) break
                if (Vault.isFull) {
                    hud.text = "Memory limit reached - swipe up to view"
                    break
                }
                shoot()
            }
        }
    }

    private fun shoot() {
        val ic = capture ?: return
        if (busy) return
        busy = true
        ic.takePicture(camExec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var jpeg: ByteArray? = null
                var rot = 0
                try {
                    val buf = image.planes[0].buffer
                    jpeg = ByteArray(buf.remaining())
                    buf.get(jpeg)
                    rot = image.imageInfo.rotationDegrees
                } catch (t: Throwable) {
                } finally {
                    image.close()
                }
                val j = jpeg
                if (j == null) { busy = false; return }
                handleJpeg(j, rot)
            }

            override fun onError(exception: ImageCaptureException) { busy = false }
        })
    }

    private fun handleJpeg(jpeg: ByteArray, rot: Int) {
        lifecycleScope.launch(Dispatchers.Default) {
            var result: Bitmap? = null
            try {
                val src = decode(jpeg, rot)
                if (src != null) {
                    result = Gloss.apply(src)
                    src.recycle()
                }
            } catch (t: Throwable) { result = null }

            withContext(Dispatchers.Main) {
                busy = false
                val r = result
                if (r != null && mode == Mode.CAMERA) {
                    if (Vault.add(r)) updateHud()
                } else {
                    r?.recycle()
                }
            }
        }
    }

    /** Decode strictly in memory - never touches a file. */
    private fun decode(jpeg: ByteArray, rot: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_DIM * 2) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null

        val m = Matrix()
        if (rot != 0) m.postRotate(rot.toFloat())
        if (MIRROR) m.postScale(-1f, 1f)
        if (!m.isIdentity) {
            val nb = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (nb != bmp) { bmp.recycle(); bmp = nb }
        }

        val mx = max(bmp.width, bmp.height)
        if (mx > MAX_DIM) {
            val s = MAX_DIM.toFloat() / mx
            val nb = Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * s).toInt().coerceAtLeast(1),
                (bmp.height * s).toInt().coerceAtLeast(1),
                true
            )
            if (nb != bmp) { bmp.recycle(); bmp = nb }
        }
        return bmp
    }

    // ---------------------------------------------------------------- ui helpers
    private fun updateHud() {
        val c = Vault.count
        hud.text = if (c == 0) "Auto photo every 10s - swipe up to view"
                   else "$c photos - swipe up to view"
    }

    private fun setCounter(pos: Int) {
        counter.text = "${pos + 1} / ${Vault.count}"
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }
}
