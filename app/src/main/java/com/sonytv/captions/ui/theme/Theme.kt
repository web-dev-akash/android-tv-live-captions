package com.sonytv.captions.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

// ---- Color palette ----------------------------------------------------------

object AppColors {
    val Background        = Color(0xFF0A0A0A)
    val Surface           = Color(0xFF1A1A1A)
    val CaptionBackground = Color(0xCC000000)   // 80% opacity black
    val Primary           = Color(0xFF4FC3F7)   // Light blue accent
    val OnPrimary         = Color(0xFF003049)
    val Secondary         = Color(0xFF81C784)   // Green for status OK
    val Error             = Color(0xFFEF5350)   // Red for errors
    val OnBackground      = Color(0xFFEEEEEE)
    val OnSurface         = Color(0xFFCCCCCC)
    val FocusHighlight    = Color(0xFF4FC3F7)
    val StatusIndicatorOk = Color(0xFF66BB6A)
    val StatusIndicatorError = Color(0xFFEF5350)
}

// ---- Theme ------------------------------------------------------------------

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SonyTVCaptionsTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary           = AppColors.Primary,
        onPrimary         = AppColors.OnPrimary,
        secondary         = AppColors.Secondary,
        background        = AppColors.Background,
        surface           = AppColors.Surface,
        onBackground      = AppColors.OnBackground,
        onSurface         = AppColors.OnSurface,
        error             = AppColors.Error
    )

    MaterialTheme(
        colorScheme = colorScheme,
        content     = content
    )
}
