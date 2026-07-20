package com.sonytv.captions.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import com.sonytv.captions.ui.theme.AppColors

// ---- TvFocusButton ----------------------------------------------------------

/**
 * A D-pad-navigable button styled for Android TV.
 * Shows a bright border on focus, suitable for 10-foot UI.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvFocusButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPrimary: Boolean = false,
    enabled: Boolean = true
) {
    var isFocused by remember { mutableStateOf(false) }

    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled               -> AppColors.Surface.copy(alpha = 0.35f)
            isFocused && isPrimary -> AppColors.Primary
            isFocused              -> AppColors.Surface.copy(alpha = 0.9f)
            isPrimary              -> AppColors.Primary.copy(alpha = 0.7f)
            else                   -> AppColors.Surface
        },
        animationSpec = tween(150),
        label = "btnBg"
    )
    val textColor by animateColorAsState(
        targetValue = when {
            !enabled               -> AppColors.OnSurface.copy(alpha = 0.35f)
            isFocused || isPrimary -> Color.White
            else                   -> AppColors.OnSurface
        },
        animationSpec = tween(150),
        label = "btnText"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isFocused && enabled) AppColors.FocusHighlight else Color.Transparent,
        animationSpec = tween(150),
        label = "btnBorder"
    )

    Box(
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .then(if (enabled) Modifier.focusable() else Modifier)
            .border(
                width = 2.dp,
                color = borderColor,
                shape = RoundedCornerShape(8.dp)
            )
            .background(bgColor, RoundedCornerShape(8.dp))
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .then(if (enabled) Modifier.clickDpadSelect(onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text       = text,
            color      = textColor,
            fontSize   = 22.sp,
            fontWeight = if (isFocused && enabled) FontWeight.Bold else FontWeight.Normal
        )
    }
}

// ---- TvSelectableRow --------------------------------------------------------

/**
 * A full-width selectable row used in the Settings screen.
 * Shows checkmark when selected, highlights on focus.
 */
@Composable
fun TvSelectableRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }

    val bgColor by animateColorAsState(
        targetValue = when {
            isSelected && isFocused -> AppColors.Primary.copy(alpha = 0.4f)
            isSelected              -> AppColors.Primary.copy(alpha = 0.2f)
            isFocused               -> AppColors.Surface
            else                    -> Color.Transparent
        },
        animationSpec = tween(150),
        label = "rowBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) AppColors.FocusHighlight else Color.Transparent,
        animationSpec = tween(150),
        label = "rowBorder"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(8.dp))
            .background(bgColor, RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .clickDpadSelect(onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text       = label,
            color      = if (isFocused || isSelected) Color.White else AppColors.OnSurface,
            fontSize   = 22.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
        )
        if (isSelected) {
            Text(text = "✓", color = AppColors.Primary, fontSize = 22.sp)
        }
    }
}

// ---- TvSectionHeader --------------------------------------------------------

@Composable
fun TvSectionHeader(title: String) {
    Text(
        text       = title.uppercase(),
        color      = AppColors.Primary,
        fontSize   = 16.sp,
        fontWeight = FontWeight.Bold,
        modifier   = Modifier.padding(start = 4.dp, bottom = 4.dp, top = 8.dp)
    )
}

// ---- ConnectionStatusIndicator ---------------------------------------------

/**
 * Small indicator dot + text showing recording / connection status and latency.
 */
@Composable
fun ConnectionStatusIndicator(
    isOk: Boolean,
    isRecording: Boolean,
    latencyMs: Long
) {
    val dotColor by animateColorAsState(
        targetValue = when {
            !isRecording -> AppColors.OnSurface.copy(alpha = 0.3f)
            isOk         -> AppColors.StatusIndicatorOk
            else         -> AppColors.StatusIndicatorError
        },
        label = "statusDot"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .background(dotColor, CircleShape)
        )
        Text(
            text = when {
                !isRecording -> "Idle"
                !isOk        -> "API Error"
                latencyMs > 0 -> "Live · ${latencyMs}ms"
                else          -> "Listening…"
            },
            color    = AppColors.OnSurface,
            fontSize = 18.sp
        )
    }
}

// ---- D-pad select key handler -----------------------------------------------

/**
 * Extension modifier that intercepts D-pad center / OK key presses and
 * calls [onClick], enabling keyboard / remote navigation for non-Button
 * composables.
 */
private fun Modifier.clickDpadSelect(onClick: () -> Unit): Modifier =
    this.onKeyEvent { event ->
        if (event.type == KeyEventType.KeyUp &&
            (event.key == Key.DirectionCenter || event.key == Key.Enter)
        ) {
            onClick()
            true
        } else {
            false
        }
    }
