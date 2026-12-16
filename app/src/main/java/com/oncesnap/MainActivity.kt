package com.oncesnap

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    enum class CameraMode { PHOTO, VIDEO, SHORT_SNAP }

    private lateinit var cameraContainer: FrameLayout
    private lateinit var previewContainer: FrameLayout
    private lateinit var receiveContainer: View
    private lateinit var viewerContainer: FrameLayout
    private lateinit var loadingOverlay: FrameLayout
    private lateinit var tvLoadingStatus: TextView

    private lateinit var cameraPreview: PreviewView
    private lateinit var focusRing: View
    private lateinit var shutterFlash: View
    private lateinit var btnCapture: FrameLayout
    private lateinit var captureInnerCircle: View
    private lateinit var btnFlash: ImageButton
    private lateinit var btnFlipCamera: ImageButton
    private lateinit var tvSessionStatus: TextView
    private lateinit var incomingSnapBanner: LinearLayout

    private lateinit var btnTimer: ImageButton
    private lateinit var tvTimerCountdown: TextView
    private lateinit var modePhoto: TextView
    private lateinit var modeVideo: TextView
    private lateinit var modeShortSnap: TextView
    private lateinit var tvRecordDuration: TextView
    private lateinit var recordIndicator: View

    private lateinit var imgCapturedPreview: ImageView
    private lateinit var btnSendSnap: MaterialButton
    private lateinit var etSnapCode: EditText
    private lateinit var imgReceivedSnap: ZoomableImageView

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var currentMode = CameraMode.PHOTO
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashEnabled = false
    private var isCapturing = false
    private var isBusy = false
    private lateinit var cameraExecutor: ExecutorService

    private var timerSeconds = 0
    private var isRecordingShortSnap = false
    private val shortSnapHandler = Handler(Looper.getMainLooper())
    private var shortSnapStartTime = 0L
    private var countdownTimer: CountDownTimer? = null

    private val ephemeralDeviceId: String = UUID.randomUUID().toString()

    private var activeSessionPin: String? = null
    private var sessionJoinedAt: Long = 0L
    private var sessionPollJob: Job? = null
    private var pendingIncomingSnap: SnapRepository.IncomingSessionSnap? = null
    private val handledSessionSnapIds: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    private var capturedJpegBytes: ByteArray? = null
    private var capturedPreviewBitmap: Bitmap? = null
    private var viewedBitmap: Bitmap? = null

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.CAMERA] == true) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        cameraExecutor = Executors.newSingleThreadExecutor()
        bindViews()
        applyWindowInsets()
        setupBackNavigation()
        setupClickListeners()
        checkPermissionsAndStart()
        handleDeepLink(intent)
        updateModeSelectionUI()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    private fun bindViews() {
        cameraContainer = findViewById(R.id.cameraContainer)
        previewContainer = findViewById(R.id.previewContainer)
        receiveContainer = findViewById(R.id.receiveContainer)
        viewerContainer = findViewById(R.id.viewerContainer)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        tvLoadingStatus = findViewById(R.id.tvLoadingStatus)

        cameraPreview = findViewById(R.id.cameraPreview)
        focusRing = findViewById(R.id.focusRing)
        shutterFlash = findViewById(R.id.shutterFlash)
        btnCapture = findViewById(R.id.btnCapture)
        captureInnerCircle = findViewById(R.id.captureInnerCircle)
        btnFlash = findViewById(R.id.btnFlash)
        btnFlipCamera = findViewById(R.id.btnFlipCamera)
        tvSessionStatus = findViewById(R.id.tvSessionStatus)
        incomingSnapBanner = findViewById(R.id.incomingSnapBanner)

        btnTimer = findViewById(R.id.btnTimer)
        tvTimerCountdown = findViewById(R.id.tvTimerCountdown)
        modePhoto = findViewById(R.id.modePhoto)
        modeVideo = findViewById(R.id.modeVideo)
        modeShortSnap = findViewById(R.id.modeShortSnap)
        tvRecordDuration = findViewById(R.id.tvRecordDuration)
        recordIndicator = findViewById(R.id.recordIndicator)

        imgCapturedPreview = findViewById(R.id.imgCapturedPreview)
        btnSendSnap = findViewById(R.id.btnSendSnap)
        etSnapCode = findViewById(R.id.etSnapCode)
        imgReceivedSnap = findViewById(R.id.imgReceivedSnap)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isBusy) return
                when {
                    viewerContainer.visibility == View.VISIBLE -> closeAndWipeViewer()
                    previewContainer.visibility == View.VISIBLE -> {
                        wipeCapturedMemory()
                        showScreen(cameraContainer)
                    }
                    receiveContainer.visibility == View.VISIBLE -> showScreen(cameraContainer)
                    else -> finish()
                }
            }
        })
    }

    private fun applyWindowInsets() {
        val cameraTopBar = findViewById<View>(R.id.cameraTopBar)
        val cameraBottomBar = findViewById<View>(R.id.cameraBottomBar)
        val previewBottomBar = findViewById<View>(R.id.previewBottomBar)
        val viewerTopBar = findViewById<View>(R.id.viewerTopBar)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootContainer)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            cameraTopBar.setPadding(
                cameraTopBar.paddingLeft,
                bars.top + dp(12),
                cameraTopBar.paddingRight,
                cameraTopBar.paddingBottom
            )
            cameraBottomBar.setPadding(
                cameraBottomBar.paddingLeft,
                cameraBottomBar.paddingTop,
                cameraBottomBar.paddingRight,
                bars.bottom + dp(20)
            )
            previewBottomBar.setPadding(
                previewBottomBar.paddingLeft,
                previewBottomBar.paddingTop,
                previewBottomBar.paddingRight,
                bars.bottom + dp(18)
            )
            receiveContainer.setPadding(
                0,
                bars.top + dp(8),
                0,
                bars.bottom + dp(16)
            )
            viewerTopBar.setPadding(
                viewerTopBar.paddingLeft,
                bars.top + dp(12),
                viewerTopBar.paddingRight,
                viewerTopBar.paddingBottom
            )
            insets
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun setupClickListeners() {
        cameraPreview.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                triggerFocusAt(event.x, event.y)
            }
            true
        }

        findViewById<View>(R.id.btnBrandHeader).setOnLongClickListener {
            showServerDialog()
            true
        }

        findViewById<View>(R.id.btnSessionPill).setOnClickListener {
            showSessionDialog()
        }

        incomingSnapBanner.setOnClickListener {
            val snap = pendingIncomingSnap ?: return@setOnClickListener
            val pin = activeSessionPin ?: return@setOnClickListener
            handledSessionSnapIds.add(snap.snapId)
            incomingSnapBanner.visibility = View.GONE
            pendingIncomingSnap = null
            openIncomingSessionSnap(pin, snap)
        }

        btnFlash.setOnClickListener {
            if (camera?.cameraInfo?.hasFlashUnit() != true) {
                Toast.makeText(this, "Flash not available", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            flashEnabled = !flashEnabled
            btnFlash.setImageResource(if (flashEnabled) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
            imageCapture?.flashMode = if (flashEnabled) {
                ImageCapture.FLASH_MODE_ON
            } else {
                ImageCapture.FLASH_MODE_OFF
            }
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }

        btnTimer.setOnClickListener {
            timerSeconds = when (timerSeconds) {
                0 -> 3
                3 -> 10
                else -> 0
            }
            updateTimerUI()
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }

        btnFlipCamera.setOnClickListener {
            if (isCapturing || isBusy || activeRecording != null) return@setOnClickListener
            it.animate().rotationBy(180f).setDuration(260L).start()
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            flashEnabled = false
            btnFlash.setImageResource(R.drawable.ic_flash_off)
            startCamera()
        }

        modePhoto.setOnClickListener { switchMode(CameraMode.PHOTO) }
        modeVideo.setOnClickListener { switchMode(CameraMode.VIDEO) }
        modeShortSnap.setOnClickListener { switchMode(CameraMode.SHORT_SNAP) }

        btnCapture.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.85f).scaleY(0.85f).setDuration(100L).start()
                    if (currentMode == CameraMode.SHORT_SNAP && !isCapturing && !isBusy) {
                        isRecordingShortSnap = true
                        shortSnapStartTime = System.currentTimeMillis()
                        shortSnapHandler.postDelayed({
                            if (isRecordingShortSnap) {
                                startShortVideoRecording()
                            }
                        }, 450L)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                    if (currentMode == CameraMode.SHORT_SNAP) {
                        isRecordingShortSnap = false
                        shortSnapHandler.removeCallbacksAndMessages(null)
                        if (activeRecording != null) {
                            stopVideoRecording()
                        } else if (System.currentTimeMillis() - shortSnapStartTime < 450L) {
                            executeCaptureAction()
                        }
                    } else if (event.action == MotionEvent.ACTION_UP) {
                        if (currentMode == CameraMode.VIDEO && activeRecording != null) {
                            stopVideoRecording()
                        } else {
                            executeCaptureAction()
                        }
                    }
                }
            }
            true
        }

        findViewById<View>(R.id.btnSwitchToOpen).setOnClickListener {
            showScreen(receiveContainer)
        }

        findViewById<View>(R.id.btnRetake).setOnClickListener {
            wipeCapturedMemory()
            showScreen(cameraContainer)
        }

        btnSendSnap.setOnClickListener {
            if (isBusy) return@setOnClickListener
            encryptAndSendSnap()
        }

        findViewById<View>(R.id.btnBackToCamera).setOnClickListener {
            showScreen(cameraContainer)
        }

        findViewById<View>(R.id.btnPasteCode).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
            if (clipText.isNotEmpty()) {
                etSnapCode.setText(extractCode(clipText))
                Toast.makeText(this, "Code pasted", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnOpenSnap).setOnClickListener {
            if (isBusy) return@setOnClickListener
            openReceivedSnap(etSnapCode.text.toString().trim())
        }

        findViewById<View>(R.id.btnBurnNow).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            closeAndWipeViewer()
        }
    }

    private fun updateTimerUI() {
        btnTimer.setImageResource(
            when (timerSeconds) {
                3 -> R.drawable.ic_timer_3
                10 -> R.drawable.ic_timer_10
                else -> R.drawable.ic_timer_off
            }
        )
    }

    private fun switchMode(mode: CameraMode) {
        if (isCapturing || isBusy || activeRecording != null) return
        currentMode = mode
        updateModeSelectionUI()
        btnCapture.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun updateModeSelectionUI() {
        val selectedColor = ContextCompat.getColor(this, R.color.amber_orange)
        val defaultColor = ContextCompat.getColor(this, R.color.text_secondary)

        modePhoto.setTextColor(if (currentMode == CameraMode.PHOTO) selectedColor else defaultColor)
        modeVideo.setTextColor(if (currentMode == CameraMode.VIDEO) selectedColor else defaultColor)
        modeShortSnap.setTextColor(if (currentMode == CameraMode.SHORT_SNAP) selectedColor else defaultColor)

        when (currentMode) {
            CameraMode.PHOTO -> {
                captureInnerCircle.setBackgroundResource(R.drawable.shutter_inner_photo)
                btnTimer.visibility = View.VISIBLE
            }
            CameraMode.VIDEO -> {
                captureInnerCircle.setBackgroundResource(R.drawable.shutter_inner_video)
                btnTimer.visibility = View.GONE
            }
            CameraMode.SHORT_SNAP -> {
                captureInnerCircle.setBackgroundResource(R.drawable.shutter_inner_short_snap)
                btnTimer.visibility = View.GONE
            }
        }
    }

    private fun executeCaptureAction() {
        if (isCapturing || isBusy) return

        if (timerSeconds > 0 && currentMode == CameraMode.PHOTO) {
            startCountdown(timerSeconds) {
                captureInRamOnly()
            }
        } else if (currentMode == CameraMode.VIDEO) {
            startVideoRecording()
        } else {
            captureInRamOnly()
        }
    }

    private fun startCountdown(seconds: Int, onFinish: () -> Unit) {
        tvTimerCountdown.visibility = View.VISIBLE
        countdownTimer?.cancel()
        countdownTimer = object : CountDownTimer((seconds * 1000).toLong(), 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val sec = (millisUntilFinished / 1000 + 1).toInt()
                tvTimerCountdown.text = sec.toString()
                btnCapture.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }

            override fun onFinish() {
                tvTimerCountdown.visibility = View.GONE
                onFinish()
            }
        }.start()
    }

    private fun triggerFocusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val factory = cameraPreview.meteringPointFactory
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)

        focusRing.x = x - focusRing.width / 2f
        focusRing.y = y - focusRing.height / 2f
        focusRing.visibility = View.VISIBLE
        focusRing.alpha = 1f
        focusRing.scaleX = 1.3f
        focusRing.scaleY = 1.3f
        focusRing.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .withEndAction {
                focusRing.animate()
                    .alpha(0f)
                    .setStartDelay(500L)
                    .setDuration(250L)
                    .withEndAction { focusRing.visibility = View.GONE }
                    .start()
            }
            .start()
    }

    private fun triggerShutterFlash() {
        shutterFlash.alpha = 0.75f
        shutterFlash.animate().alpha(0f).setDuration(220L).start()
    }

    private fun handleDeepLink(intent: Intent?) {
        val data: Uri = intent?.data ?: return
        val codeParam = data.getQueryParameter("c")
        if (!codeParam.isNullOrBlank()) {
            etSnapCode.setText(codeParam)
            showScreen(receiveContainer)
        }
    }

    private fun showScreen(target: View) {
        val screens = listOf(cameraContainer, previewContainer, receiveContainer, viewerContainer)
        screens.forEach { screen ->
            if (screen == target) {
                if (screen.visibility != View.VISIBLE) {
                    screen.alpha = 0f
                    screen.visibility = View.VISIBLE
                    screen.animate().alpha(1f).setDuration(180L).start()
                }
            } else {
                screen.visibility = View.GONE
            }
        }
        if (target == previewContainer) {
            btnSendSnap.text = if (activeSessionPin != null) {
                "Send to Session #$activeSessionPin"
            } else {
                "Send Snap"
            }
        }
    }

    private fun setLoading(show: Boolean, message: String = "") {
        isBusy = show
        loadingOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (message.isNotEmpty()) tvLoadingStatus.text = message
    }

    private fun checkPermissionsAndStart() {
        val required = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        permissionsLauncher.launch(required)
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(cameraPreview.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(
                    if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                )
                .build()

            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)

            val cameraSelector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    cameraSelector,
                    preview,
                    imageCapture,
                    videoCapture
                )
                val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
                btnFlash.alpha = if (hasFlash) 1f else 0.4f
            } catch (e: Exception) {
                Toast.makeText(this, "Camera failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun captureInRamOnly() {
        val capture = imageCapture ?: return
        isCapturing = true
        triggerShutterFlash()
        setLoading(true, "Capturing in RAM...")

        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val buffer = image.planes[0].buffer
                        val rawBytes = ByteArray(buffer.remaining())
                        buffer.get(rawBytes)
                        val rotation = image.imageInfo.rotationDegrees

                        val rawBitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                        Crypto.wipe(rawBytes)

                        if (rawBitmap == null) {
                            throw IllegalStateException("Could not decode camera frame")
                        }

                        val oriented = transformBitmap(
                            rawBitmap,
                            rotation.toFloat(),
                            mirror = (lensFacing == CameraSelector.LENS_FACING_FRONT)
                        )
                        if (oriented != rawBitmap) rawBitmap.recycle()

                        val out = ByteArrayOutputStream()
                        oriented.compress(Bitmap.CompressFormat.JPEG, 78, out)
                        val compressedBytes = out.toByteArray()

                        runOnUiThread {
                            isCapturing = false
                            if (isFinishing || isDestroyed) {
                                Crypto.wipe(compressedBytes)
                                oriented.recycle()
                                return@runOnUiThread
                            }
                            wipeCapturedMemory()
                            capturedJpegBytes = compressedBytes
                            capturedPreviewBitmap = oriented
                            imgCapturedPreview.setImageBitmap(oriented)
                            setLoading(false)
                            showScreen(previewContainer)
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            isCapturing = false
                            setLoading(false)
                            Toast.makeText(
                                this@MainActivity,
                                "Capture error: ${e.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } finally {
                        image.close()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        isCapturing = false
                        setLoading(false)
                        Toast.makeText(
                            this@MainActivity,
                            "Camera error: ${exception.message}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    private fun startVideoRecording() {
        val videoCap = videoCapture ?: return
        val tempFile = File(cacheDir, "snap_video_${System.currentTimeMillis()}.mp4")
        val outputOptions = FileOutputOptions.Builder(tempFile).build()

        recordIndicator.visibility = View.VISIBLE
        tvRecordDuration.visibility = View.VISIBLE
        tvRecordDuration.text = "00:00"

        activeRecording = videoCap.output
            .prepareRecording(this, outputOptions)
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(this)) { recordEvent ->
                if (recordEvent is VideoRecordEvent.Status) {
                    val durationSec = recordEvent.recordingStats.recordedDurationNanos / 1_000_000_000L
                    val minutes = durationSec / 60
                    val seconds = durationSec % 60
                    tvRecordDuration.text = String.format("%02d:%02d", minutes, seconds)
                } else if (recordEvent is VideoRecordEvent.Finalize) {
                    recordIndicator.visibility = View.GONE
                    tvRecordDuration.visibility = View.GONE
                    if (!recordEvent.hasError()) {
                        processRecordedVideo(tempFile)
                    } else {
                        tempFile.delete()
                        Toast.makeText(this, "Recording error", Toast.LENGTH_SHORT).show()
                    }
                    activeRecording = null
                }
            }
    }

    @SuppressLint("MissingPermission")
    private fun startShortVideoRecording() {
        val videoCap = videoCapture ?: return
        val tempFile = File(cacheDir, "short_snap_${System.currentTimeMillis()}.mp4")
        val outputOptions = FileOutputOptions.Builder(tempFile).build()

        recordIndicator.visibility = View.VISIBLE
        tvRecordDuration.visibility = View.VISIBLE
        tvRecordDuration.text = "HOLDING"

        activeRecording = videoCap.output
            .prepareRecording(this, outputOptions)
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(this)) { recordEvent ->
                if (recordEvent is VideoRecordEvent.Finalize) {
                    recordIndicator.visibility = View.GONE
                    tvRecordDuration.visibility = View.GONE
                    if (!recordEvent.hasError()) {
                        processRecordedVideo(tempFile)
                    } else {
                        tempFile.delete()
                    }
                    activeRecording = null
                }
            }
    }

    private fun stopVideoRecording() {
        activeRecording?.stop()
        activeRecording = null
    }

    private fun processRecordedVideo(file: File) {
        setLoading(true, "Processing video...")
        lifecycleScope.launch(Dispatchers.Default) {
            try {
                val bytes = file.readBytes()
                file.delete()
                withContext(Dispatchers.Main) {
                    wipeCapturedMemory()
                    capturedJpegBytes = bytes
                    imgCapturedPreview.setImageResource(R.drawable.ic_video_preview_thumb)
                    setLoading(false)
                    showScreen(previewContainer)
                }
            } catch (e: Exception) {
                file.delete()
                withContext(Dispatchers.Main) {
                    setLoading(false)
                    Toast.makeText(
                        this@MainActivity,
                        "Video error: ${e.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun transformBitmap(source: Bitmap, rotationDegrees: Float, mirror: Boolean): Bitmap {
        val maxDim = 1280f
        val scale = minOf(1f, maxDim / maxOf(source.width, source.height))
        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (rotationDegrees != 0f) postRotate(rotationDegrees)
            if (mirror) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun encryptAndSendSnap() {
        val dbUrl = Config.getDatabaseUrl(this)
        val bytesToSend = capturedJpegBytes ?: return
        val sessionPin = activeSessionPin

        setLoading(true, "Encrypting in RAM...")

        lifecycleScope.launch {
            try {
                if (sessionPin != null) {
                    withContext(Dispatchers.Default) {
                        val encrypted = Crypto.encrypt(bytesToSend)
                        SnapRepository.sendSnapToSession(
                            baseUrl = dbUrl,
                            pin = sessionPin,
                            senderId = ephemeralDeviceId,
                            cipherBase64 = encrypted.cipherBase64,
                            keyBase64Url = encrypted.keyBase64Url
                        )
                    }
                    wipeCapturedMemory()
                    setLoading(false)
                    showScreen(cameraContainer)
                    Toast.makeText(
                        this@MainActivity,
                        "Sent to Session #$sessionPin (0 copies saved)",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val shareCode = withContext(Dispatchers.Default) {
                        val encrypted = Crypto.encrypt(bytesToSend)
                        val snapId = SnapRepository.uploadEncryptedSnap(dbUrl, encrypted.cipherBase64)
                        "$snapId-${encrypted.keyBase64Url}"
                    }
                    wipeCapturedMemory()
                    setLoading(false)
                    showScreen(cameraContainer)
                    showCustomShareDialog(shareCode)
                }
            } catch (e: Exception) {
                setLoading(false)
                Toast.makeText(
                    this@MainActivity,
                    "Failed: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showCustomShareDialog(shareCode: String) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_share_snap, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }

        val tvCode = dialogView.findViewById<TextView>(R.id.tvDialogCode)
        val btnShare = dialogView.findViewById<MaterialButton>(R.id.btnDialogShare)
        val btnCopy = dialogView.findViewById<MaterialButton>(R.id.btnDialogCopy)
        val btnDone = dialogView.findViewById<MaterialButton>(R.id.btnDialogDone)

        tvCode.text = shareCode

        btnShare.setOnClickListener {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareCode)
            }
            startActivity(Intent.createChooser(intent, "Send One-Time Snap"))
            dialog.dismiss()
        }

        btnCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("OnceSnap Code", shareCode))
            Toast.makeText(this, "Code copied", Toast.LENGTH_SHORT).show()
        }

        btnDone.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showSessionDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_session, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }

        val activeBox = dialogView.findViewById<LinearLayout>(R.id.layoutActiveSessionBox)
        val joinBox = dialogView.findViewById<LinearLayout>(R.id.layoutJoinSessionBox)
        val tvActivePin = dialogView.findViewById<TextView>(R.id.tvActivePin)
        val etPin = dialogView.findViewById<EditText>(R.id.etSessionPin)

        val currentPin = activeSessionPin
        if (currentPin != null) {
            activeBox.visibility = View.VISIBLE
            joinBox.visibility = View.GONE
            tvActivePin.text = currentPin
        } else {
            activeBox.visibility = View.GONE
            joinBox.visibility = View.VISIBLE
        }

        dialogView.findViewById<MaterialButton>(R.id.btnCreateNewSession).setOnClickListener {
            dialog.dismiss()
            startNewLiveSession()
        }

        dialogView.findViewById<MaterialButton>(R.id.btnJoinExistingSession).setOnClickListener {
            val pin = etPin.text.toString().trim()
            if (pin.length != 6) {
                Toast.makeText(this, "Enter 6-digit Session PIN", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog.dismiss()
            joinExistingLiveSession(pin)
        }

        dialogView.findViewById<MaterialButton>(R.id.btnShareSessionPin).setOnClickListener {
            val pinToShare = activeSessionPin ?: return@setOnClickListener
            val msg = "Join my private OnceSnap Live Session with PIN: $pinToShare"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, msg)
            }
            startActivity(Intent.createChooser(intent, "Invite to Session"))
        }

        dialogView.findViewById<MaterialButton>(R.id.btnLeaveSession).setOnClickListener {
            leaveLiveSession()
            dialog.dismiss()
            Toast.makeText(this, "Session ended & wiped", Toast.LENGTH_SHORT).show()
        }

        dialogView.findViewById<MaterialButton>(R.id.btnCloseSessionDialog).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun startNewLiveSession() {
        val dbUrl = Config.getDatabaseUrl(this)
        setLoading(true, "Creating private session...")

        lifecycleScope.launch {
            try {
                val res = SnapRepository.createLiveSession(dbUrl, ephemeralDeviceId)
                activateSessionState(res.pin, res.joinedAt)
                setLoading(false)
                Toast.makeText(
                    this@MainActivity,
                    "Session #${res.pin} active",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                setLoading(false)
                Toast.makeText(this@MainActivity, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun joinExistingLiveSession(pin: String) {
        val dbUrl = Config.getDatabaseUrl(this)
        setLoading(true, "Joining session...")

        lifecycleScope.launch {
            try {
                val res = SnapRepository.joinLiveSession(dbUrl, pin, ephemeralDeviceId)
                activateSessionState(res.pin, res.joinedAt)
                setLoading(false)
                if (res.isolatedNewSession) {
                    Toast.makeText(
                        this@MainActivity,
                        "Session busy — started fresh isolated Session #${res.pin}",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "Joined Session #${res.pin} (Past snaps hidden)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                setLoading(false)
                Toast.makeText(this@MainActivity, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun activateSessionState(pin: String, joinedAt: Long) {
        sessionPollJob?.cancel()
        pendingIncomingSnap = null
        handledSessionSnapIds.clear()
        incomingSnapBanner.visibility = View.GONE

        activeSessionPin = pin
        sessionJoinedAt = joinedAt
        tvSessionStatus.text = "Session #$pin"
        tvSessionStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_green))

        val dbUrl = Config.getDatabaseUrl(this)
        sessionPollJob = lifecycleScope.launch {
            while (isActive && activeSessionPin == pin) {
                if (!isBusy && viewerContainer.visibility != View.VISIBLE) {
                    val incoming = SnapRepository.pollLatestSessionSnap(
                        baseUrl = dbUrl,
                        pin = pin,
                        myDeviceId = ephemeralDeviceId,
                        joinedAt = sessionJoinedAt
                    )
                    if (incoming != null &&
                        !handledSessionSnapIds.contains(incoming.snapId) &&
                        incoming.snapId != pendingIncomingSnap?.snapId
                    ) {
                        pendingIncomingSnap = incoming
                        incomingSnapBanner.visibility = View.VISIBLE
                    }
                }
                delay(2200L)
            }
        }
    }

    private fun leaveLiveSession() {
        sessionPollJob?.cancel()
        sessionPollJob = null
        activeSessionPin = null
        sessionJoinedAt = 0L
        pendingIncomingSnap = null
        handledSessionSnapIds.clear()
        incomingSnapBanner.visibility = View.GONE
        tvSessionStatus.text = "Live Session"
        tvSessionStatus.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
    }

    private fun openIncomingSessionSnap(pin: String, snap: SnapRepository.IncomingSessionSnap) {
        val dbUrl = Config.getDatabaseUrl(this)
        setLoading(true, "Opening & deleting from server...")

        lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.Default) {
                    val cipherBase64 = SnapRepository.fetchAndBurnSessionSnap(dbUrl, pin, snap.snapId)
                    val plainBytes = Crypto.decrypt(cipherBase64, snap.keyBase64Url)
                    val decoded = BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size)
                    Crypto.wipe(plainBytes)
                    decoded ?: throw IllegalStateException("Could not decode image")
                }

                viewedBitmap = bitmap
                imgReceivedSnap.setImageBitmap(bitmap)
                setLoading(false)
                showScreen(viewerContainer)
            } catch (e: Exception) {
                setLoading(false)
                Toast.makeText(
                    this@MainActivity,
                    e.message ?: "Photo unavailable",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openReceivedSnap(rawInput: String) {
        val dbUrl = Config.getDatabaseUrl(this)
        val cleaned = extractCode(rawInput)
        val parts = cleaned.split("-", limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            Toast.makeText(this, "Invalid Snap Code format", Toast.LENGTH_SHORT).show()
            return
        }

        val snapId = parts[0].trim()
        val keyBase64Url = parts[1].trim()
        setLoading(true, "Opening & deleting from server...")

        lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.Default) {
                    val cipherBase64 = SnapRepository.fetchAndBurnSnap(dbUrl, snapId)
                    val plainBytes = Crypto.decrypt(cipherBase64, keyBase64Url)
                    val decoded = BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size)
                    Crypto.wipe(plainBytes)
                    decoded ?: throw IllegalStateException("Could not decode image")
                }

                etSnapCode.setText("")
                viewedBitmap = bitmap
                imgReceivedSnap.setImageBitmap(bitmap)
                setLoading(false)
                showScreen(viewerContainer)
            } catch (e: Exception) {
                setLoading(false)
                Toast.makeText(
                    this@MainActivity,
                    e.message ?: "Could not open snap",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun extractCode(input: String): String {
        val trimmed = input.trim()
        val marker = "oncesnap://view?c="
        if (trimmed.contains(marker)) {
            return trimmed.substringAfter(marker).substringBefore(" ").substringBefore("\n").trim()
        }
        return trimmed.lines().firstOrNull { it.contains("-") }?.trim() ?: trimmed
    }

    private fun closeAndWipeViewer() {
        imgReceivedSnap.setImageDrawable(null)
        viewedBitmap?.recycle()
        viewedBitmap = null
        showScreen(cameraContainer)
        Toast.makeText(this, "Photo closed & wiped forever", Toast.LENGTH_SHORT).show()
    }

    private fun wipeCapturedMemory() {
        imgCapturedPreview.setImageDrawable(null)
        Crypto.wipe(capturedJpegBytes)
        capturedJpegBytes = null
        capturedPreviewBitmap?.recycle()
        capturedPreviewBitmap = null
    }

    private fun showServerDialog() {
        val input = EditText(this).apply {
            hint = "https://ohsnap-a06f8-default-rtdb.firebaseio.com"
            setText(Config.getDatabaseUrl(this@MainActivity))
            setPadding(48, 32, 48, 32)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Server URL")
            .setMessage("Pre-configured with OHSNAP Firebase URL.")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("https://")) {
                    Config.saveDatabaseUrl(this, url)
                    Toast.makeText(this, "Server URL updated", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .create()

        dialog.window?.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        dialog.show()
    }

    override fun onPause() {
        super.onPause()
        if (viewerContainer.visibility == View.VISIBLE) {
            closeAndWipeViewer()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        countdownTimer?.cancel()
        shortSnapHandler.removeCallbacksAndMessages(null)
        activeRecording?.stop()
        sessionPollJob?.cancel()
        wipeCapturedMemory()
        imgReceivedSnap.setImageDrawable(null)
        viewedBitmap?.recycle()
        viewedBitmap = null
        cameraExecutor.shutdown()
    }
}
