package com.simplecamera.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding

/**
 * Full-screen video settings shown as its own screen on top of the camera (not a popup).
 *
 * Only the options the current camera reports as supported are listed. A choice is saved to the
 * same [SharedPreferences] the camera reads as soon as it is tapped; [MainActivity] then rebuilds
 * the Recorder / VideoCapture when the user returns if the effective quality or frame rate changed.
 */
class VideoSettingsActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()
        setContentView(R.layout.activity_video_settings)
        applyWindowInsets()

        prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)

        val qualityNames = intent.getStringArrayListExtra(EXTRA_QUALITY_NAMES).orEmpty()
        val fpsOptions = intent.getIntArrayExtra(EXTRA_FPS_OPTIONS)?.toList().orEmpty()
        val fallbackQuality = intent.getStringExtra(EXTRA_SELECTED_QUALITY)
        val fallbackFps = intent.getIntExtra(EXTRA_SELECTED_FPS, MainActivity.DEFAULT_VIDEO_FPS)

        val qualityGroup = findViewById<RadioGroup>(R.id.qualityGroup)
        val fpsGroup = findViewById<RadioGroup>(R.id.fpsGroup)

        // Reading the saved choices (not just the launch extras) keeps the right options checked
        // after a rotation or process recreation.
        val savedQuality = prefs.getString(MainActivity.KEY_VIDEO_QUALITY, null)
        val checkedQuality = savedQuality?.takeIf { it in qualityNames } ?: fallbackQuality
        buildOptions(qualityGroup, qualityNames, { qualityLabel(it) }, checkedQuality) { name ->
            prefs.edit().putString(MainActivity.KEY_VIDEO_QUALITY, name).apply()
        }

        val savedFps = prefs.getInt(MainActivity.KEY_VIDEO_FPS, MainActivity.DEFAULT_VIDEO_FPS)
        val checkedFps = savedFps.takeIf { it in fpsOptions } ?: fallbackFps.takeIf { it in fpsOptions }
        buildOptions(fpsGroup, fpsOptions, { getString(R.string.fps_value, it) }, checkedFps) { fps ->
            prefs.edit().putInt(MainActivity.KEY_VIDEO_FPS, fps).apply()
        }

        findViewById<ImageButton>(R.id.settingsBackButton).setOnClickListener { finish() }
    }

    private fun <T> buildOptions(
        group: RadioGroup,
        options: List<T>,
        label: (T) -> String,
        selected: T?,
        onSelected: (T) -> Unit,
    ) {
        val buttonTint = ContextCompat.getColorStateList(this, R.color.radio_button_tint)
        // Selection is restored from SharedPreferences (not view state), so generated view ids
        // never collide with saved instance state after rotation or process recreation.
        group.isSaveEnabled = false
        var checkedId = View.NO_ID
        for (option in options) {
            val button = layoutInflater.inflate(R.layout.view_settings_option, group, false) as RadioButton
            button.id = View.generateViewId()
            button.isSaveEnabled = false
            button.tag = option
            button.text = label(option)
            button.buttonTintList = buttonTint
            group.addView(button)
            if (option == selected) {
                checkedId = button.id
            }
        }
        if (checkedId != View.NO_ID) {
            group.check(checkedId)
        }
        // Attached after the initial check so restoring the saved/effective choice does not write prefs.
        group.setOnCheckedChangeListener { radioGroup, id ->
            val tag = radioGroup.findViewById<RadioButton>(id)?.tag ?: return@setOnCheckedChangeListener
            @Suppress("UNCHECKED_CAST")
            onSelected(tag as T)
        }
    }

    private fun qualityLabel(name: String): String = getString(
        when (name) {
            QUALITY_UHD -> R.string.quality_uhd
            QUALITY_FHD -> R.string.quality_fhd
            QUALITY_HD -> R.string.quality_hd
            else -> R.string.quality_sd
        },
    )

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

    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.settingsRoot)
        val density = resources.displayMetrics.density
        fun px(dp: Int): Int = (dp * density + 0.5f).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            root.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
            )
            insets
        }
    }

    companion object {
        const val EXTRA_QUALITY_NAMES = "quality_names"
        const val EXTRA_FPS_OPTIONS = "fps_options"
        const val EXTRA_SELECTED_QUALITY = "selected_quality"
        const val EXTRA_SELECTED_FPS = "selected_fps"

        private const val QUALITY_UHD = "UHD"
        private const val QUALITY_FHD = "FHD"
        private const val QUALITY_HD = "HD"
    }
}
