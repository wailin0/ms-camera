package com.simplecamera.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.media.MediaActionSound
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ExperimentalCameraInfo
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.PendingRecording
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A deliberately plain camera.
 *
 * Photos come straight from CameraX's [ImageCapture] JPEG pipeline: no filters, no beauty mode,
 * no effects, and no bitmap post-processing. Videos come straight from CameraX's
 * [VideoCapture] + [Recorder] pipeline (camera frames + microphone audio, H.264/AVC in MP4);
 * the app never re-encodes or post-processes them. Both are written to the phone's standard
 * camera roll, DCIM/Camera, so they appear in the gallery's main view right next to camera photos.
 *
 * The app uses only AndroidX libraries. It has no Google Play services dependency and no
 * internet permission, so it works on Huawei phones without Google apps.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var flashButton: ImageButton
    private lateinit var videoSettingsButton: ImageButton
    private lateinit var recordingTimer: TextView
    private lateinit var controlsContainer: LinearLayout
    private lateinit var zoomScroll: HorizontalScrollView
    private lateinit var zoomBar: LinearLayout
    private lateinit var modeBar: LinearLayout
    private lateinit var photoModeButton: TextView
    private lateinit var videoModeButton: TextView
    private lateinit var bottomBar: LinearLayout
    private lateinit var galleryButton: ImageButton
    private lateinit var shutterButton: ImageButton
    private lateinit var switchCameraButton: ImageButton
    private lateinit var messageOverlay: LinearLayout
    private lateinit var messageIcon: ImageView
    private lateinit var messageTitle: TextView
    private lateinit var messageText: TextView
    private lateinit var messageAction: Button

    private lateinit var prefs: SharedPreferences
    private lateinit var mainExecutor: Executor

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraProviderRequested = false
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recorder: Recorder? = null

    private var activeRecording: Recording? = null
    private var pendingVideoFile: File? = null
    private var isRecording = false
    private var recordingStartedAt = 0L

    private var mode = MODE_PHOTO
    private var currentLensFacing = CameraSelector.LENS_FACING_BACK
    private var flashOn = false
    private var torchOn = false
    private var hasBackCamera = false
    private var hasFrontCamera = false
    private var isCapturing = false
    private var isBinding = false
    private var isMessageVisible = false
    private var systemSounds: MediaActionSound? = null
    private var thumbnailExecutor: ExecutorService? = null
    private var thumbnailRequest = 0
    private var displayManager: DisplayManager? = null
    private var lastTargetRotation = -1
    private var topSafeInsetPx = 0
    private var boundVideoQuality: Quality? = null
    private var boundVideoFps: Int? = null

    private var zoomPresets: List<Float> = emptyList()
    private var zoomSelected: Float? = null
    private var zoomObserver: Observer<ZoomState>? = null
    private var observedZoomState: LiveData<ZoomState>? = null

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerTick = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val elapsed = (SystemClock.elapsedRealtime() - recordingStartedAt).coerceAtLeast(0L)
            val text = formatDuration(elapsed)
            if (recordingTimer.text.toString() != text) {
                recordingTimer.text = text
            }
            timerHandler.postDelayed(this, TIMER_TICK_MS)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            updateTargetRotation()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (hasRequiredPermissions()) {
            ensureCameraStarted()
        } else {
            prefs.edit().putBoolean(KEY_PERMISSION_DENIED, true).apply()
            showPermissionMessage()
        }
    }

    /** Microphone access is optional: videos are simply silent if the user declines. */
    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted && mode == MODE_VIDEO) {
            Toast.makeText(this, R.string.mic_denied_silent, Toast.LENGTH_LONG).show()
        }
        if (::shutterButton.isInitialized) refreshControls()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()

        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mainExecutor = ContextCompat.getMainExecutor(this)
        thumbnailExecutor = Executors.newSingleThreadExecutor()

        savedInstanceState?.let { state ->
            flashOn = state.getBoolean(STATE_FLASH_ON, false)
            torchOn = state.getBoolean(STATE_TORCH_ON, false)
            currentLensFacing = state.getInt(STATE_LENS_FACING, CameraSelector.LENS_FACING_BACK)
            mode = state.getInt(STATE_MODE, MODE_PHOTO)
        }

        bindViews()
        applyWindowInsets()
        setupPreview()
        setupControls()
        setupSystemSounds()
        refreshControls()
    }

    override fun onStart() {
        super.onStart()
        val manager = getSystemService(DisplayManager::class.java)
        displayManager = manager
        manager?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
    }

    override fun onStop() {
        if (isRecording) {
            // Leaving the app finishes and saves the current clip instead of losing it.
            stopRecording()
            stopRecordingTimer()
        }
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (hasRequiredPermissions()) {
            ensureCameraStarted()
            applyPendingVideoSettings()
        } else {
            stopCamera()
            showPermissionMessage()
            if (!prefs.getBoolean(KEY_PERMISSION_ASKED, false)) {
                prefs.edit().putBoolean(KEY_PERMISSION_ASKED, true).apply()
                permissionLauncher.launch(requiredPermissions())
            }
        }
        refreshGalleryThumbnail()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FLASH_ON, flashOn)
        outState.putBoolean(STATE_TORCH_ON, torchOn)
        outState.putInt(STATE_LENS_FACING, currentLensFacing)
        outState.putInt(STATE_MODE, mode)
    }

    override fun onDestroy() {
        stopRecordingTimer()
        activeRecording?.let { recording ->
            try {
                recording.close()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to close recording", e)
            }
        }
        activeRecording = null
        previewView.animate().cancel()
        systemSounds?.release()
        systemSounds = null
        thumbnailExecutor?.shutdownNow()
        thumbnailExecutor = null
        cameraProvider?.unbindAll()
        cameraProvider = null
        releaseCamera()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Window and views
    // ---------------------------------------------------------------------------------------------

    private fun configureEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // Android 15+ enforces edge-to-edge and ignores these bar colours.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
            @Suppress("DEPRECATION")
            window.isNavigationBarContrastEnforced = false
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun bindViews() {
        previewView = findViewById(R.id.previewView)
        flashButton = findViewById(R.id.flashButton)
        videoSettingsButton = findViewById(R.id.videoSettingsButton)
        recordingTimer = findViewById(R.id.recordingTimer)
        controlsContainer = findViewById(R.id.controlsContainer)
        zoomScroll = findViewById(R.id.zoomScroll)
        zoomBar = findViewById(R.id.zoomBar)
        modeBar = findViewById(R.id.modeBar)
        photoModeButton = findViewById(R.id.photoModeButton)
        videoModeButton = findViewById(R.id.videoModeButton)
        bottomBar = findViewById(R.id.bottomBar)
        galleryButton = findViewById(R.id.galleryButton)
        shutterButton = findViewById(R.id.shutterButton)
        switchCameraButton = findViewById(R.id.switchCameraButton)
        messageOverlay = findViewById(R.id.messageOverlay)
        messageIcon = findViewById(R.id.messageIcon)
        messageTitle = findViewById(R.id.messageTitle)
        messageText = findViewById(R.id.messageText)
        messageAction = findViewById(R.id.messageAction)
        controlsContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePreviewBounds()
        }
    }

    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.root)
        val density = resources.displayMetrics.density
        fun px(dp: Int): Int = (dp * density + 0.5f).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )

            val flashParams = flashButton.layoutParams as FrameLayout.LayoutParams
            flashParams.topMargin = bars.top + px(12)
            flashParams.marginEnd = bars.right + px(16)
            flashButton.layoutParams = flashParams

            val settingsParams = videoSettingsButton.layoutParams as FrameLayout.LayoutParams
            settingsParams.topMargin = bars.top + px(12)
            settingsParams.marginStart = bars.left + px(16)
            videoSettingsButton.layoutParams = settingsParams

            val timerParams = recordingTimer.layoutParams as FrameLayout.LayoutParams
            timerParams.topMargin = bars.top + px(28)
            recordingTimer.layoutParams = timerParams

            // The control cluster is centred, so use equal side padding for any landscape cutout/nav bar.
            val sideInset = maxOf(bars.left, bars.right)
            controlsContainer.updatePadding(
                left = sideInset + px(16),
                top = px(4),
                right = sideInset + px(16),
                bottom = bars.bottom + px(12),
            )

            topSafeInsetPx = bars.top
            updatePreviewBounds()

            messageOverlay.updatePadding(
                left = bars.left + px(32),
                top = bars.top + px(24),
                right = bars.right + px(32),
                bottom = bars.bottom + px(24),
            )
            insets
        }
    }

    /**
     * In portrait the preview is confined to the space between the top buttons and the bottom
     * control stack (zoom presets, mode switch, shutter), so the 4:3 frame is never covered by
     * controls. In landscape the preview fills the screen behind the controls as before.
     */
    private fun updatePreviewBounds() {
        val params = previewView.layoutParams as? FrameLayout.LayoutParams ?: return
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val topMargin = if (portrait) topSafeInsetPx + dp(TOP_RESERVED_HEIGHT_DP) else 0
        val bottomMargin = if (portrait) controlsContainer.height else 0
        if (params.topMargin == topMargin && params.bottomMargin == bottomMargin) return
        params.topMargin = topMargin
        params.bottomMargin = bottomMargin
        previewView.layoutParams = params
    }

    private fun setupPreview() {
        // TextureView-based preview is the most predictable across Huawei/HarmonyOS devices.
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        // Show the whole 4:3 camera frame instead of cropping its sides to fill a tall screen.
        // This matches the full field of view of the saved photo (no extra zoom-in) and leaves
        // black bars for the controls, like the stock camera's 4:3 photo viewfinder.
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
    }

    private fun setupControls() {
        flashButton.setOnClickListener { toggleFlash() }
        shutterButton.setOnClickListener { onShutterClicked() }
        switchCameraButton.setOnClickListener { switchCamera() }
        galleryButton.setOnClickListener { openGallery() }
        videoSettingsButton.setOnClickListener { onVideoSettingsClicked() }
        photoModeButton.setOnClickListener { switchToMode(MODE_PHOTO) }
        videoModeButton.setOnClickListener { switchToMode(MODE_VIDEO) }
    }

    /** Loads the standard system camera sounds once so the first shot/recording is not silent. */
    private fun setupSystemSounds() {
        if (systemSounds != null) return
        try {
            val sound = MediaActionSound()
            var loadedAny = false
            // Video start/stop sounds were added in Android 10; older ROMs only know the shutter click.
            val soundIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                intArrayOf(
                    MediaActionSound.SHUTTER_CLICK,
                    MediaActionSound.START_VIDEO_RECORDING,
                    MediaActionSound.STOP_VIDEO_RECORDING,
                )
            } else {
                intArrayOf(MediaActionSound.SHUTTER_CLICK)
            }
            for (soundId in soundIds) {
                try {
                    sound.load(soundId)
                    loadedAny = true
                } catch (e: RuntimeException) {
                    Log.w(TAG, "System sound $soundId unavailable", e)
                }
            }
            if (loadedAny) {
                systemSounds = sound
            } else {
                sound.release()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "System sounds unavailable", e)
            systemSounds = null
        }
    }

    private fun playSystemSound(soundId: Int) {
        val sound = systemSounds ?: return
        val isVideoSound = soundId == MediaActionSound.START_VIDEO_RECORDING ||
            soundId == MediaActionSound.STOP_VIDEO_RECORDING
        if (isVideoSound && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            sound.play(soundId)
        } catch (e: RuntimeException) {
            Log.w(TAG, "System sound not ready", e)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Camera lifecycle
    // ---------------------------------------------------------------------------------------------

    private fun ensureCameraStarted() {
        if (!hasRequiredPermissions()) return
        if (camera != null || isBinding) return

        val readyProvider = cameraProvider
        if (readyProvider != null) {
            bindCamera()
            return
        }
        if (cameraProviderRequested) return

        cameraProviderRequested = true
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener(
            {
                if (isDestroyed || isFinishing) return@addListener
                cameraProviderRequested = false
                cameraProvider = try {
                    providerFuture.get()
                } catch (e: Exception) {
                    Log.w(TAG, "Camera provider unavailable", e)
                    null
                }

                if (cameraProvider == null) {
                    releaseCamera()
                    refreshControls()
                    showCameraUnavailableError()
                    return@addListener
                }

                if (hasRequiredPermissions()) {
                    bindCamera()
                } else {
                    stopCamera()
                    showPermissionMessage()
                }
            },
            mainExecutor,
        )
    }

    /**
     * Binds [Preview] plus either [ImageCapture] (photo mode) or [VideoCapture] with a [Recorder]
     * (video mode) to the current lens.
     *
     * @param fallbackLensFacing if binding a newly selected lens fails, retry once with the
     * previously working lens instead of leaving the user on an error screen.
     */
    private fun bindCamera(fallbackLensFacing: Int? = null) {
        val provider = cameraProvider ?: return
        if (isBinding) return

        isBinding = true
        var retryWithFallback = false
        try {
            val canUseBack = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
            val canUseFront = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)

            if (!canUseBack && !canUseFront) {
                provider.unbindAll()
                releaseCamera()
                refreshControls()
                showNoCameraError()
                return
            }

            if (currentLensFacing == CameraSelector.LENS_FACING_BACK && !canUseBack) {
                currentLensFacing = CameraSelector.LENS_FACING_FRONT
            }
            if (currentLensFacing == CameraSelector.LENS_FACING_FRONT && !canUseFront) {
                currentLensFacing = CameraSelector.LENS_FACING_BACK
            }

            val selector = currentSelector()

            val rotation = currentDisplayRotation()
            lastTargetRotation = rotation

            val newPreview = Preview.Builder()
                .setTargetRotation(rotation)
                .build()
                .apply { setSurfaceProvider(previewView.surfaceProvider) }

            val videoMode = mode == MODE_VIDEO
            var newImageCapture: ImageCapture? = null
            var newRecorder: Recorder? = null
            var newVideoCapture: VideoCapture<Recorder>? = null
            var newBoundQuality: Quality? = null
            var newBoundFps: Int? = null

            if (videoMode) {
                // Higher qualities that the current camera cannot encode fall back to the closest
                // lower supported quality (e.g. 4K on the rear camera -> 1080p on the front).
                val requestedQuality = requestedVideoQuality()
                val qualitySelector = QualitySelector.from(
                    requestedQuality,
                    FallbackStrategy.lowerQualityOrHigherThan(requestedQuality),
                )
                val recorder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .build()
                val captureBuilder = VideoCapture.Builder(recorder)
                    .setTargetRotation(rotation)
                val info = cameraInfoFor(provider, selector)
                newBoundQuality = info
                    ?.let { effectiveQuality(requestedQuality, supportedSdrQualities(it)) }
                    ?: requestedQuality
                newBoundFps = info?.let {
                    effectiveFrameRate(requestedVideoFps(), supportedFrameRateRanges(it))
                }
                newBoundFps?.let { fps ->
                    captureBuilder.setTargetFrameRate(Range(fps, fps))
                }
                newRecorder = recorder
                newVideoCapture = captureBuilder.build()
            } else {
                // Plain JPEG straight from the camera pipeline. Rotation metadata is written by
                // CameraX; pixel data is never filtered or re-encoded by this app.
                newImageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(100)
                    .setTargetRotation(rotation)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .build()
            }

            provider.unbindAll()
            clearZoomObserver()
            zoomBar.removeAllViews()
            zoomPresets = emptyList()
            zoomSelected = null
            camera = null
            preview = null
            imageCapture = null
            videoCapture = null
            recorder = null

            val boundCamera = if (newVideoCapture != null) {
                provider.bindToLifecycle(this, selector, newPreview, newVideoCapture)
            } else {
                provider.bindToLifecycle(this, selector, newPreview, newImageCapture)
            }
            camera = boundCamera
            preview = newPreview
            imageCapture = newImageCapture
            videoCapture = newVideoCapture
            recorder = newRecorder
            boundVideoQuality = newBoundQuality
            boundVideoFps = newBoundFps
            hasBackCamera = canUseBack
            hasFrontCamera = canUseFront

            observeZoom(boundCamera)
            applyFlashMode()
            applyTorch()
            refreshControls()
            hideMessageOverlay()
            previewView.animate().alpha(1f).setDuration(180L).start()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to bind camera", e)
            cameraProvider?.unbindAll()
            releaseCamera()
            refreshControls()
            if (fallbackLensFacing != null) {
                currentLensFacing = fallbackLensFacing
                retryWithFallback = true
            } else {
                showCameraUnavailableError()
            }
        } finally {
            isBinding = false
        }

        if (retryWithFallback) {
            bindCamera()
        }
    }

    private fun stopCamera() {
        cameraProvider?.unbindAll()
        releaseCamera()
        previewView.animate().cancel()
        previewView.alpha = 0f
        refreshControls()
    }

    private fun releaseCamera() {
        stopRecordingTimer()
        activeRecording?.let { recording ->
            try {
                recording.close()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to close recording", e)
            }
        }
        activeRecording = null
        pendingVideoFile = null
        isRecording = false
        recordingTimer.visibility = View.GONE
        clearZoomObserver()
        zoomBar.removeAllViews()
        zoomPresets = emptyList()
        zoomSelected = null
        camera = null
        preview = null
        imageCapture = null
        videoCapture = null
        recorder = null
        boundVideoQuality = null
        boundVideoFps = null
        isCapturing = false
        hasBackCamera = false
        hasFrontCamera = false
    }

    private fun currentDisplayRotation(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }

    /** Keeps preview and capture/recording upright when the display rotates without recreating the UI. */
    private fun updateTargetRotation() {
        val rotation = currentDisplayRotation()
        if (rotation == lastTargetRotation) return
        lastTargetRotation = rotation
        preview?.targetRotation = rotation
        imageCapture?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
    }

    // ---------------------------------------------------------------------------------------------
    // Zoom presets
    // ---------------------------------------------------------------------------------------------

    private fun observeZoom(boundCamera: Camera) {
        val live = try {
            boundCamera.cameraInfo.zoomState
        } catch (e: Exception) {
            Log.w(TAG, "Zoom state unavailable", e)
            return
        }
        clearZoomObserver()
        val observer = Observer<ZoomState> { state -> onZoomState(state) }
        zoomObserver = observer
        observedZoomState = live
        live.observe(this, observer)
    }

    private fun clearZoomObserver() {
        val observer = zoomObserver
        if (observer != null) {
            observedZoomState?.removeObserver(observer)
        }
        zoomObserver = null
        observedZoomState = null
    }

    private fun onZoomState(state: ZoomState) {
        val presets = zoomPresetsFor(state.minZoomRatio, state.maxZoomRatio)
        if (presets != zoomPresets) {
            zoomPresets = presets
            rebuildZoomBar()
        }
        val current = state.zoomRatio
        val nearest = presets.minByOrNull { abs(it - current) }
        val selected = nearest?.takeIf { abs(it - current) <= ZOOM_MATCH_TOLERANCE }
        if (selected != zoomSelected) {
            zoomSelected = selected
            updateZoomSelection()
        }
    }

    /** Maps the camera's zoom range to simple zoom-out / zoom-in presets. */
    private fun zoomPresetsFor(minZoom: Float, maxZoom: Float): List<Float> {
        if (!(minZoom > 0f) || !(maxZoom >= 1f)) return emptyList()
        val presets = ArrayList<Float>()
        if (minZoom < 0.95f) {
            // A zoom-out (ultra-wide) lens usually starts at 0.5x-0.6x on Android 11+.
            val ultraWide = ceil(minZoom * 10f - 0.0001f).toInt() / 10f
            if (ultraWide < 0.95f && ultraWide >= minZoom - 0.001f && ultraWide <= maxZoom + 0.001f) {
                presets.add(ultraWide)
            }
        }
        for (preset in ZOOM_STEPS) {
            if (preset >= minZoom - 0.001f && preset <= maxZoom + 0.001f) {
                presets.add(preset)
            }
        }
        return presets
    }

    private fun rebuildZoomBar() {
        zoomBar.removeAllViews()
        zoomPresets.forEachIndexed { index, preset ->
            val chip = layoutInflater.inflate(R.layout.view_zoom_chip, zoomBar, false) as TextView
            val label = formatZoomLabel(preset)
            chip.text = label
            chip.contentDescription = getString(R.string.zoom_preset_description, label)
            chip.tag = preset
            val params = chip.layoutParams as LinearLayout.LayoutParams
            params.marginEnd = if (index < zoomPresets.lastIndex) dp(8) else 0
            chip.layoutParams = params
            chip.setOnClickListener { view -> onZoomPresetClicked(preset, view) }
            zoomBar.addView(chip)
        }
        updateZoomSelection()
        refreshControls()
    }

    private fun updateZoomSelection() {
        for (i in 0 until zoomBar.childCount) {
            val chip = zoomBar.getChildAt(i)
            val preset = chip.tag as? Float ?: continue
            chip.isSelected = preset == zoomSelected
        }
    }

    private fun onZoomPresetClicked(preset: Float, view: View) {
        if (isRecording || isCapturing || isBinding) return
        val cam = camera ?: return
        view.tapHaptic()
        zoomSelected = preset
        updateZoomSelection()
        try {
            cam.cameraControl.setZoomRatio(preset)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to change zoom", e)
        }
    }

    private fun formatZoomLabel(ratio: Float): String {
        val rounded = ratio.roundToInt()
        return if (abs(ratio - rounded) < 0.005f) {
            "${rounded}x"
        } else {
            String.format(Locale.US, "%.1fx", ratio)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Controls
    // ---------------------------------------------------------------------------------------------

    private fun refreshControls() {
        val bound = camera != null
        val isVideo = mode == MODE_VIDEO
        val idle = bound && !isCapturing && !isRecording
        val flashAvailable = bound && camera?.cameraInfo?.hasFlashUnit() == true
        val flashActive = if (isVideo) torchOn else flashOn

        val shutterEnabled = if (isVideo) {
            bound && if (isRecording) activeRecording != null else !isCapturing
        } else {
            idle
        }
        shutterButton.isEnabled = shutterEnabled
        shutterButton.alpha = if (shutterEnabled) 1f else 0.45f
        shutterButton.setBackgroundResource(
            when {
                !isVideo -> R.drawable.bg_shutter_button
                isRecording -> R.drawable.bg_shutter_recording
                else -> R.drawable.bg_shutter_video
            },
        )
        shutterButton.contentDescription = getString(
            when {
                !isVideo -> R.string.shutter_description
                isRecording -> R.string.shutter_stop_recording
                else -> R.string.shutter_start_recording
            },
        )

        // Photo mode: flash for the next photo. Video mode: continuous torch (even while recording).
        val flashEnabled = flashAvailable && if (isVideo) bound else idle
        flashButton.isEnabled = flashEnabled
        flashButton.alpha = when {
            !flashAvailable -> 0.35f
            !flashEnabled -> 0.55f
            else -> 1f
        }
        flashButton.setImageResource(
            if (flashActive && flashAvailable) R.drawable.ic_flash_on else R.drawable.ic_flash_off,
        )
        flashButton.contentDescription = getString(
            when {
                !flashAvailable -> R.string.flash_unavailable
                isVideo -> if (flashActive) R.string.light_turn_off else R.string.light_turn_on
                flashActive -> R.string.flash_turn_off
                else -> R.string.flash_turn_on
            },
        )

        val canSwitchLens = bound && hasBackCamera && hasFrontCamera
        switchCameraButton.isEnabled = idle && canSwitchLens
        switchCameraButton.alpha = when {
            !canSwitchLens -> 0.3f
            !idle -> 0.55f
            else -> 1f
        }

        galleryButton.isEnabled = !isRecording
        galleryButton.alpha = if (isRecording) 0.45f else 1f

        val canChangeMode = bound && !isCapturing && !isRecording
        photoModeButton.isSelected = !isVideo
        videoModeButton.isSelected = isVideo
        photoModeButton.isEnabled = canChangeMode
        videoModeButton.isEnabled = canChangeMode
        photoModeButton.alpha = if (canChangeMode) 1f else 0.6f
        videoModeButton.alpha = if (canChangeMode) 1f else 0.6f

        val showZoom = bound && zoomPresets.size >= 2
        zoomScroll.visibility = if (showZoom) View.VISIBLE else View.GONE
        val zoomEnabled = showZoom && idle
        for (i in 0 until zoomBar.childCount) {
            val chip = zoomBar.getChildAt(i)
            chip.isEnabled = zoomEnabled
            chip.alpha = if (zoomEnabled) 1f else 0.6f
        }

        videoSettingsButton.visibility = if (isVideo) View.VISIBLE else View.GONE
        val settingsEnabled = bound && isVideo && !isRecording && !isCapturing
        videoSettingsButton.isEnabled = settingsEnabled
        videoSettingsButton.alpha = if (settingsEnabled) 1f else 0.45f
    }

    private fun onShutterClicked() {
        if (mode == MODE_VIDEO) {
            if (isRecording) stopRecording() else startRecording()
        } else {
            takePhoto()
        }
    }

    private fun toggleFlash() {
        val cam = camera ?: return
        if (cam.cameraInfo.hasFlashUnit() != true) return

        if (mode == MODE_VIDEO) {
            if (isBinding) return
            torchOn = !torchOn
            flashButton.tapHaptic()
            applyTorch()
            refreshControls()
            return
        }

        if (isCapturing || isRecording) return
        flashOn = !flashOn
        flashButton.tapHaptic()
        applyFlashMode()
        refreshControls()
    }

    private fun applyFlashMode() {
        val capture = imageCapture ?: return
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        capture.flashMode = if (flashOn && hasFlash) {
            ImageCapture.FLASH_MODE_ON
        } else {
            ImageCapture.FLASH_MODE_OFF
        }
    }

    /** Video mode uses the flash unit as a continuous torch instead of a still-photo flash. */
    private fun applyTorch() {
        if (mode != MODE_VIDEO) return
        val cam = camera ?: return
        val hasFlash = cam.cameraInfo.hasFlashUnit()
        try {
            cam.cameraControl.enableTorch(torchOn && hasFlash)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to change torch", e)
        }
    }

    private fun switchCamera() {
        if (isCapturing || isRecording || isBinding) return
        if (!hasBackCamera || !hasFrontCamera) return

        val previousLens = currentLensFacing
        currentLensFacing = if (previousLens == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        switchCameraButton.tapHaptic()
        bindCamera(fallbackLensFacing = previousLens)
    }

    private fun switchToMode(newMode: Int) {
        if (mode == newMode || isBinding || isCapturing || isRecording || camera == null) return
        val button = if (newMode == MODE_VIDEO) videoModeButton else photoModeButton
        button.tapHaptic()
        mode = newMode
        refreshControls()
        bindCamera()
        if (newMode == MODE_VIDEO) {
            requestAudioPermissionIfNeeded()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Taking and saving photos
    // ---------------------------------------------------------------------------------------------

    private fun takePhoto() {
        if (isCapturing || isRecording || mode != MODE_PHOTO) return
        val capture = imageCapture ?: return
        if (camera == null) return

        isCapturing = true
        shutterButton.tapHaptic()
        playSystemSound(MediaActionSound.SHUTTER_CLICK)
        refreshControls()

        val fileName = newPhotoFileName()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            takePhotoToMediaStore(capture, fileName)
        } else {
            takePhotoToLegacyFile(capture, fileName)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun takePhotoToMediaStore(capture: ImageCapture, fileName: String) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPE_JPEG)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/$CAMERA_FOLDER")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values,
        ).build()

        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (isDestroyed || isFinishing) return
                    val savedUri = outputFileResults.savedUri
                    if (savedUri == null) {
                        onPhotoFailed(null)
                    } else {
                        onPhotoSaved(savedUri)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    if (isDestroyed || isFinishing) return
                    onPhotoFailed(exception)
                }
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun takePhotoToLegacyFile(capture: ImageCapture, fileName: String) {
        val albumDir = legacyCameraAlbumDir()
        if (albumDir == null) {
            onPhotoFailed(null)
            return
        }

        val photoFile = File(albumDir, fileName)
        val options = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (isDestroyed || isFinishing) return
                    // Android 9 and older need the file indexed by MediaStore before it appears
                    // in Gallery.
                    MediaScannerConnection.scanFile(
                        applicationContext,
                        arrayOf(photoFile.absolutePath),
                        arrayOf(MIME_TYPE_JPEG),
                    ) { _, uri ->
                        mainExecutor.execute {
                            if (isDestroyed || isFinishing) return@execute
                            if (uri != null) {
                                onPhotoSaved(uri)
                            } else {
                                // The file itself was written, so unlock the UI.
                                isCapturing = false
                                refreshControls()
                            }
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    if (isDestroyed || isFinishing) return
                    onPhotoFailed(exception)
                }
            },
        )
    }

    private fun onPhotoSaved(uri: Uri) {
        prefs.edit()
            .putString(KEY_LAST_MEDIA_URI, uri.toString())
            .putString(KEY_LAST_MEDIA_MIME, MIME_TYPE_JPEG)
            .apply()
        isCapturing = false
        refreshControls()
        refreshGalleryThumbnail()
    }

    private fun onPhotoFailed(exception: ImageCaptureException?) {
        if (exception != null) {
            Log.w(TAG, "Photo capture failed", exception)
        } else {
            Log.w(TAG, "Photo capture failed")
        }
        isCapturing = false
        refreshControls()
        Toast.makeText(this, R.string.photo_failed, Toast.LENGTH_SHORT).show()
    }

    private fun newPhotoFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return "IMG_$stamp.jpg"
    }

    // ---------------------------------------------------------------------------------------------
    // Video recording
    // ---------------------------------------------------------------------------------------------

    private fun startRecording() {
        if (isRecording || isCapturing || mode != MODE_VIDEO) return
        val rec = recorder ?: return
        if (videoCapture == null || camera == null) return

        val pending: PendingRecording
        val legacyFile: File?
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pending = rec.prepareRecording(this, buildVideoMediaStoreOptions())
                legacyFile = null
            } else {
                val albumDir = legacyCameraAlbumDir() ?: throw IOException("Cannot create album folder")
                val file = File(albumDir, newVideoFileName())
                pending = rec.prepareRecording(this, FileOutputOptions.Builder(file).build())
                legacyFile = file
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to prepare recording", e)
            Toast.makeText(this, R.string.video_failed, Toast.LENGTH_SHORT).show()
            return
        }

        val prepared = if (canRecordAudio()) {
            try {
                pending.withAudioEnabled()
            } catch (e: Exception) {
                Log.w(TAG, "Audio unavailable; recording silent video", e)
                pending
            }
        } else {
            pending
        }

        val started = try {
            prepared.start(mainExecutor) { event -> onVideoRecordEvent(event) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to start recording", e)
            Toast.makeText(this, R.string.video_failed, Toast.LENGTH_SHORT).show()
            return
        }

        activeRecording = started
        pendingVideoFile = legacyFile
        isRecording = true
        recordingStartedAt = SystemClock.elapsedRealtime()
        recordingTimer.text = formatDuration(0L)
        recordingTimer.visibility = View.VISIBLE
        startRecordingTimer()
        shutterButton.tapHaptic()
        playSystemSound(MediaActionSound.START_VIDEO_RECORDING)
        refreshControls()
    }

    private fun stopRecording() {
        val recording = activeRecording ?: return
        activeRecording = null
        shutterButton.tapHaptic()
        playSystemSound(MediaActionSound.STOP_VIDEO_RECORDING)
        try {
            recording.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to stop recording", e)
            resetRecordingUi()
            pendingVideoFile = null
            Toast.makeText(this, R.string.video_failed, Toast.LENGTH_SHORT).show()
        }
        refreshControls()
    }

    private fun resetRecordingUi() {
        stopRecordingTimer()
        recordingTimer.visibility = View.GONE
        isRecording = false
        activeRecording = null
    }

    private fun onVideoRecordEvent(event: VideoRecordEvent) {
        if (event is VideoRecordEvent.Finalize) {
            onRecordingFinalized(event)
        }
    }

    private fun onRecordingFinalized(event: VideoRecordEvent.Finalize) {
        val legacyFile = pendingVideoFile
        resetRecordingUi()
        pendingVideoFile = null
        if (isDestroyed || isFinishing) return
        refreshControls()

        val uri = event.outputResults.outputUri
        val error = event.error
        val saved = uri != Uri.EMPTY && (
            error == VideoRecordEvent.Finalize.ERROR_NONE ||
                error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ||
                error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
                error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
            )
        if (!saved) {
            if (error != VideoRecordEvent.Finalize.ERROR_NONE) {
                Log.w(TAG, "Video recording failed with error $error", event.cause)
            }
            Toast.makeText(this, R.string.video_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (error != VideoRecordEvent.Finalize.ERROR_NONE) {
            Log.w(TAG, "Video finalized with error $error; partial clip kept", event.cause)
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && legacyFile != null) {
            // Android 9 and older need the file indexed by MediaStore before it appears in Gallery.
            MediaScannerConnection.scanFile(
                applicationContext,
                arrayOf(legacyFile.absolutePath),
                arrayOf(MIME_TYPE_MP4),
            ) { _, scannedUri ->
                mainExecutor.execute {
                    if (isDestroyed || isFinishing) return@execute
                    val resultUri = scannedUri ?: uri
                    if (resultUri.scheme == "file") {
                        refreshGalleryThumbnail()
                    } else {
                        onVideoSaved(resultUri)
                    }
                }
            }
        } else {
            onVideoSaved(uri)
        }
    }

    private fun onVideoSaved(uri: Uri) {
        prefs.edit()
            .putString(KEY_LAST_MEDIA_URI, uri.toString())
            .putString(KEY_LAST_MEDIA_MIME, MIME_TYPE_MP4)
            .apply()
        refreshGalleryThumbnail()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildVideoMediaStoreOptions(): MediaStoreOutputOptions {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, newVideoFileName())
            put(MediaStore.Video.Media.MIME_TYPE, MIME_TYPE_MP4)
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/$CAMERA_FOLDER")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
        }
        return MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        ).setContentValues(values).build()
    }

    private fun newVideoFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return "VID_$stamp.mp4"
    }

    @Suppress("DEPRECATION")
    private fun legacyCameraAlbumDir(): File? {
        val dcimDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
        val albumDir = File(dcimDir, CAMERA_FOLDER)
        return if (albumDir.exists() || albumDir.mkdirs()) albumDir else null
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun canRecordAudio(): Boolean =
        hasAudioPermission() && packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    private fun requestAudioPermissionIfNeeded() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) return
        if (hasAudioPermission()) return
        val asked = prefs.getBoolean(KEY_AUDIO_ASKED, false)
        val shouldAsk = !asked || shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        if (shouldAsk) {
            prefs.edit().putBoolean(KEY_AUDIO_ASKED, true).apply()
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            Toast.makeText(this, R.string.mic_denied_silent, Toast.LENGTH_LONG).show()
        }
    }

    private fun startRecordingTimer() {
        timerHandler.removeCallbacks(timerTick)
        timerHandler.post(timerTick)
    }

    private fun stopRecordingTimer() {
        timerHandler.removeCallbacks(timerTick)
    }

    private fun formatDuration(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Video settings (resolution and frame rate)
    // ---------------------------------------------------------------------------------------------

    private fun onVideoSettingsClicked() {
        if (mode != MODE_VIDEO || isRecording || isCapturing || isBinding) return
        val info = camera?.cameraInfo ?: return
        videoSettingsButton.tapHaptic()

        val supportedQualities = supportedSdrQualities(info)
        val qualityOptions = if (supportedQualities.isEmpty()) QUALITY_ORDER else supportedQualities
        val effectiveQuality = effectiveQuality(requestedVideoQuality(), supportedQualities)

        val ranges = supportedFrameRateRanges(info)
        val supportedFps = FPS_OPTIONS.filter { isFrameRateSupported(ranges, it) }
        val fpsOptions = if (supportedFps.isEmpty()) listOf(DEFAULT_VIDEO_FPS) else supportedFps
        val effectiveFps = effectiveFrameRate(requestedVideoFps(), ranges) ?: DEFAULT_VIDEO_FPS

        // Opens the settings as its own screen on the activity stack (not a popup), so the system
        // Back gesture/button and the header arrow return straight to the camera.
        val intent = Intent(this, VideoSettingsActivity::class.java).apply {
            putStringArrayListExtra(
                VideoSettingsActivity.EXTRA_QUALITY_NAMES,
                ArrayList(qualityOptions.map { qualityName(it) }),
            )
            putExtra(VideoSettingsActivity.EXTRA_FPS_OPTIONS, fpsOptions.toIntArray())
            putExtra(VideoSettingsActivity.EXTRA_SELECTED_QUALITY, qualityName(effectiveQuality))
            putExtra(VideoSettingsActivity.EXTRA_SELECTED_FPS, effectiveFps)
        }
        if (!tryStartActivity(intent)) {
            Toast.makeText(this, R.string.cannot_open_settings, Toast.LENGTH_SHORT).show()
        }
    }

    /** Rebuilds the video use cases when the settings screen changed quality or frame rate. */
    private fun applyPendingVideoSettings() {
        if (mode != MODE_VIDEO || camera == null || isBinding || isRecording || isCapturing) return
        val provider = cameraProvider ?: return
        val info = cameraInfoFor(provider, currentSelector()) ?: return
        val effectiveQuality = effectiveQuality(requestedVideoQuality(), supportedSdrQualities(info))
        val effectiveFps = effectiveFrameRate(requestedVideoFps(), supportedFrameRateRanges(info))
        if (effectiveQuality != boundVideoQuality || effectiveFps != boundVideoFps) {
            // Recorder quality and VideoCapture frame rate are fixed when the use cases are built.
            bindCamera()
        }
    }

    private fun currentSelector(): CameraSelector =
        if (currentLensFacing == CameraSelector.LENS_FACING_FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

    @OptIn(ExperimentalCameraInfo::class)
    private fun cameraInfoFor(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
    ): CameraInfo? = try {
        provider.getCameraInfo(selector)
    } catch (e: Exception) {
        Log.w(TAG, "Camera info unavailable", e)
        null
    }

    private fun requestedVideoQuality(): Quality =
        qualityFromName(prefs.getString(KEY_VIDEO_QUALITY, null)) ?: DEFAULT_VIDEO_QUALITY

    private fun requestedVideoFps(): Int {
        val saved = prefs.getInt(KEY_VIDEO_FPS, DEFAULT_VIDEO_FPS)
        return if (saved in FPS_OPTIONS) saved else DEFAULT_VIDEO_FPS
    }

    private fun supportedSdrQualities(info: CameraInfo): List<Quality> {
        val supported = try {
            Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query video qualities", e)
            return emptyList()
        }
        return QUALITY_ORDER.filter { quality -> supported.any { it == quality } }
    }

    /** Mirrors Recorder's fallback: prefer the closest lower supported quality, else higher. */
    private fun effectiveQuality(requested: Quality, supported: List<Quality>): Quality {
        if (supported.isEmpty() || requested in supported) return requested
        val requestedIndex = QUALITY_ORDER.indexOf(requested)
        if (requestedIndex >= 0) {
            for (i in requestedIndex + 1 until QUALITY_ORDER.size) {
                if (QUALITY_ORDER[i] in supported) return QUALITY_ORDER[i]
            }
            for (i in requestedIndex - 1 downTo 0) {
                if (QUALITY_ORDER[i] in supported) return QUALITY_ORDER[i]
            }
        }
        return supported.first()
    }

    private fun supportedFrameRateRanges(info: CameraInfo): Set<Range<Int>> = try {
        info.supportedFrameRateRanges
    } catch (e: Exception) {
        Log.w(TAG, "Unable to query frame rates", e)
        emptySet()
    }

    /**
     * A fixed frame rate is only offered when one of the camera's AE ranges tops out at it
     * (e.g. [30, 30] or [15, 30] for 30 fps). Ranges only report the camera's AE capability;
     * the encoder/camera may still decline a rate for a specific resolution.
     */
    private fun isFrameRateSupported(ranges: Set<Range<Int>>, fps: Int): Boolean =
        ranges.any { it.upper == fps }

    private fun effectiveFrameRate(preferred: Int, ranges: Set<Range<Int>>): Int? {
        val options = FPS_OPTIONS.filter { isFrameRateSupported(ranges, it) }
        if (options.isEmpty()) return null
        if (preferred in options) return preferred
        if (DEFAULT_VIDEO_FPS in options) return DEFAULT_VIDEO_FPS
        return options.minByOrNull { abs(it - preferred) }
    }

    private fun qualityName(quality: Quality): String = when {
        quality == Quality.UHD -> "UHD"
        quality == Quality.FHD -> "FHD"
        quality == Quality.HD -> "HD"
        else -> "SD"
    }

    private fun qualityFromName(name: String?): Quality? = when (name) {
        "UHD" -> Quality.UHD
        "FHD" -> Quality.FHD
        "HD" -> Quality.HD
        "SD" -> Quality.SD
        else -> null
    }

    // ---------------------------------------------------------------------------------------------
    // Gallery
    // ---------------------------------------------------------------------------------------------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    /** Shows the newest saved photo/video as the gallery button's thumbnail, or the icon if there is none. */
    private fun refreshGalleryThumbnail() {
        val request = ++thumbnailRequest
        val saved = prefs.getString(KEY_LAST_MEDIA_URI, null)
        if (saved == null) {
            showGalleryIcon()
            return
        }
        val executor = thumbnailExecutor ?: return
        val uri = Uri.parse(saved)
        executor.execute {
            val bitmap = loadGalleryThumbnail(uri)
            mainExecutor.execute {
                if (isDestroyed || request != thumbnailRequest) return@execute
                if (bitmap != null) {
                    showGalleryThumbnail(bitmap)
                } else {
                    prefs.edit()
                        .remove(KEY_LAST_MEDIA_URI)
                        .remove(KEY_LAST_MEDIA_MIME)
                        .apply()
                    showGalleryIcon()
                }
            }
        }
    }

    private fun showGalleryIcon() {
        val pad = dp(16)
        ImageViewCompat.setImageTintList(galleryButton, ColorStateList.valueOf(Color.WHITE))
        galleryButton.setPadding(pad, pad, pad, pad)
        galleryButton.scaleType = ImageView.ScaleType.FIT_CENTER
        galleryButton.setImageResource(R.drawable.ic_gallery)
    }

    private fun showGalleryThumbnail(bitmap: Bitmap) {
        val thumbnail = RoundedBitmapDrawableFactory.create(resources, bitmap).apply {
            isCircular = true
            setAntiAlias(true)
        }
        val pad = dp(3)
        ImageViewCompat.setImageTintList(galleryButton, null)
        galleryButton.setPadding(pad, pad, pad, pad)
        galleryButton.scaleType = ImageView.ScaleType.CENTER_CROP
        galleryButton.setImageDrawable(thumbnail)
    }

    /** Runs on [thumbnailExecutor]. Returns a small square center-cropped bitmap, or null if unreadable. */
    private fun loadGalleryThumbnail(uri: Uri): Bitmap? {
        val target = dp(50).coerceAtLeast(1)
        return try {
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Works for both images and videos on Android 10+.
                contentResolver.loadThumbnail(uri, Size(target * 2, target * 2), null)
            } else {
                decodeLegacyThumbnail(uri, target * 2) ?: decodeLegacyVideoFrame(uri)
            }
            raw?.let { centerCropSquare(it, target) }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun decodeLegacyThumbnail(uri: Uri, target: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val minSide = minOf(bounds.outWidth, bounds.outHeight)
        while (minSide / (sample * 2) >= target) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    /** Android 9 and older: grab a representative frame from a just-recorded video file. */
    private fun decodeLegacyVideoFrame(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            retriever.getFrameAtTime()
        } catch (e: RuntimeException) {
            null
        } finally {
            try {
                retriever.release()
            } catch (e: RuntimeException) {
                // Nothing left to release.
            }
        }
    }

    private fun centerCropSquare(source: Bitmap, size: Int): Bitmap {
        val side = minOf(source.width, source.height)
        val crop = Bitmap.createBitmap(
            source,
            (source.width - side) / 2,
            (source.height - side) / 2,
            side,
            side,
        )
        if (crop !== source) source.recycle()
        if (side == size) return crop
        val scaled = Bitmap.createScaledBitmap(crop, size, size, true)
        if (scaled !== crop) crop.recycle()
        return scaled
    }

    private fun openGallery() {
        galleryButton.tapHaptic()

        // Prefer opening the newest photo/video from this app. That takes the user straight to the
        // shot in Huawei Gallery (or whichever gallery app is installed).
        val lastMediaUri = readableLastMediaUri()
        if (lastMediaUri != null) {
            val mime = prefs.getString(KEY_LAST_MEDIA_MIME, null) ?: MIME_TYPE_IMAGE
            val viewLastMedia = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(lastMediaUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (tryStartActivity(viewLastMedia)) return
        }

        // No media yet (or no viewer for it): open the gallery app's main screen.
        val galleryHome = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)
        if (tryStartActivity(galleryHome)) return

        // Last resort for ROMs that only handle a collection view.
        val imageCollection = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MIME_TYPE_IMAGE)
        }
        if (!tryStartActivity(imageCollection)) {
            Toast.makeText(this, R.string.no_gallery_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun readableLastMediaUri(): Uri? {
        val saved = prefs.getString(KEY_LAST_MEDIA_URI, null) ?: return null
        val uri = Uri.parse(saved)
        val readable = try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (e: IOException) {
            false
        } catch (e: SecurityException) {
            false
        }
        if (!readable) {
            prefs.edit()
                .remove(KEY_LAST_MEDIA_URI)
                .remove(KEY_LAST_MEDIA_MIME)
                .apply()
            return null
        }
        return uri
    }

    private fun tryStartActivity(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    // ---------------------------------------------------------------------------------------------
    // Messages and permissions
    // ---------------------------------------------------------------------------------------------

    private fun showPermissionMessage() {
        val deniedBefore = prefs.getBoolean(KEY_PERMISSION_DENIED, false)
        val canAskAgain = !deniedBefore ||
            requiredPermissions().any { shouldShowRequestPermissionRationale(it) }
        val messageRes = if (needsLegacyStoragePermission()) {
            R.string.permission_message_camera_storage
        } else {
            R.string.permission_message_camera
        }

        showMessageOverlay(
            iconRes = R.drawable.ic_camera,
            title = getString(R.string.permission_title),
            message = getString(messageRes),
            actionText = getString(
                if (canAskAgain) R.string.permission_action_allow else R.string.permission_action_settings,
            ),
        ) {
            if (canAskAgain) {
                permissionLauncher.launch(requiredPermissions())
            } else {
                openAppSettings()
            }
        }
    }

    private fun showCameraUnavailableError() {
        showMessageOverlay(
            iconRes = R.drawable.ic_camera,
            title = getString(R.string.camera_unavailable_title),
            message = getString(R.string.camera_unavailable_message),
            actionText = getString(R.string.camera_unavailable_action),
        ) {
            hideMessageOverlay()
            ensureCameraStarted()
        }
    }

    private fun showNoCameraError() {
        showMessageOverlay(
            iconRes = R.drawable.ic_camera,
            title = getString(R.string.no_camera_title),
            message = getString(R.string.no_camera_message),
            actionText = null,
            onAction = null,
        )
    }

    private fun showMessageOverlay(
        iconRes: Int,
        title: String,
        message: String,
        actionText: String?,
        onAction: (() -> Unit)?,
    ) {
        messageIcon.setImageResource(iconRes)
        messageTitle.text = title
        messageText.text = message

        if (actionText != null && onAction != null) {
            messageAction.visibility = View.VISIBLE
            messageAction.text = actionText
            messageAction.setOnClickListener { view ->
                view.tapHaptic()
                onAction()
            }
        } else {
            messageAction.visibility = View.GONE
            messageAction.setOnClickListener(null)
        }

        messageOverlay.visibility = View.VISIBLE
        isMessageVisible = true
        previewView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        controlsContainer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        flashButton.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        videoSettingsButton.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        recordingTimer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (actionText != null) {
            messageAction.requestFocus()
        }
    }

    private fun hideMessageOverlay() {
        if (!isMessageVisible) return
        messageOverlay.visibility = View.GONE
        isMessageVisible = false
        previewView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        controlsContainer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        flashButton.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        videoSettingsButton.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        recordingTimer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        if (!tryStartActivity(intent)) {
            Toast.makeText(this, R.string.cannot_open_settings, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requiredPermissions(): Array<String> =
        if (needsLegacyStoragePermission()) {
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        } else {
            arrayOf(Manifest.permission.CAMERA)
        }

    private fun hasRequiredPermissions(): Boolean = requiredPermissions().all { permission ->
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun needsLegacyStoragePermission(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P

    private fun View.tapHaptic() {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    companion object {
        private const val TAG = "SimpleCamera"
        internal const val PREFS_NAME = "simple_camera_prefs"
        private const val KEY_PERMISSION_ASKED = "permission_asked"
        private const val KEY_PERMISSION_DENIED = "permission_denied"
        private const val KEY_AUDIO_ASKED = "audio_permission_asked"

        // The key string stays "last_photo_uri" for people upgrading from photo-only versions;
        // it now stores the newest saved photo or video.
        private const val KEY_LAST_MEDIA_URI = "last_photo_uri"
        private const val KEY_LAST_MEDIA_MIME = "last_media_mime"
        internal const val KEY_VIDEO_QUALITY = "video_quality"
        internal const val KEY_VIDEO_FPS = "video_fps"

        private const val STATE_FLASH_ON = "flash_on"
        private const val STATE_TORCH_ON = "torch_on"
        private const val STATE_LENS_FACING = "lens_facing"
        private const val STATE_MODE = "capture_mode"

        private const val MODE_PHOTO = 0
        private const val MODE_VIDEO = 1
        internal const val DEFAULT_VIDEO_FPS = 30
        private const val TIMER_TICK_MS = 250L
        private const val ZOOM_MATCH_TOLERANCE = 0.06f
        private const val TOP_RESERVED_HEIGHT_DP = 72

        private const val CAMERA_FOLDER = "Camera"
        private const val MIME_TYPE_JPEG = "image/jpeg"
        private const val MIME_TYPE_MP4 = "video/mp4"
        private const val MIME_TYPE_IMAGE = "image/*"

        private val ZOOM_STEPS = listOf(1f, 2f, 5f, 10f, 30f)
        private val FPS_OPTIONS = listOf(24, 30, 60)
        private val DEFAULT_VIDEO_QUALITY: Quality = Quality.FHD
        private val QUALITY_ORDER: List<Quality> = listOf(
            Quality.UHD,
            Quality.FHD,
            Quality.HD,
            Quality.SD,
        )
    }
}
