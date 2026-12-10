package com.wihub.tv.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.DisplayMetrics
import androidx.appcompat.app.AppCompatActivity
import com.wihub.tv.data.UiScalePreferences
import kotlin.math.roundToInt

/**
 * Base Activity that applies the user-chosen proportional UI scale (80%..135%)
 * uniformly across fonts (sp), cards/icons/margins (dp), and logos by adjusting densityDpi.
 */
abstract class WiHubBaseActivity : AppCompatActivity() {

    private var appliedUiScalePercent: Int = UiScalePreferences.DEFAULT_PERCENT

    override fun attachBaseContext(newBase: Context) {
        val percent = UiScalePreferences.getPercent(newBase)
        appliedUiScalePercent = percent
        if (percent == 100) {
            super.attachBaseContext(newBase)
            return
        }
        val scale = percent / 100f
        val config = Configuration(newBase.resources.configuration)
        val baseDpi = if (config.densityDpi > 0) config.densityDpi else DisplayMetrics.DENSITY_XHIGH
        config.densityDpi = (baseDpi * scale).roundToInt().coerceIn(120, 640)
        config.fontScale = 1.0f
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedUiScalePercent = UiScalePreferences.getPercent(this)
    }

    override fun onResume() {
        super.onResume()
        val latest = UiScalePreferences.getPercent(this)
        if (latest != appliedUiScalePercent) {
            appliedUiScalePercent = latest
            recreate()
        }
    }
}
