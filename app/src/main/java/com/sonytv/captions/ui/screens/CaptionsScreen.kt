package com.sonytv.captions.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.*
import com.sonytv.captions.audio.REMOTE_MIC_PORT
import com.sonytv.captions.ui.components.*
import com.sonytv.captions.ui.theme.AppColors
import com.sonytv.captions.viewmodel.CaptionsViewModel
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalConfiguration
import com.sonytv.captions.model.SupportedLanguage

/**
 * Main screen composable.
 *
 * Layout (10-foot UI):
 *  ┌────────────────────────────────────────────────────┐
 *  │  [◉ Status]  [Language ▾]  [Mic ▾]               │  ← Top bar
 *  │                                                    │
 *  │              (content area)                        │
 *  │                                                    │
 *  │  ┌──────────────────────────────────────────────┐  │
 *  │  │  Caption line 1                              │  │  ← Caption overlay
 *  │  │  Caption line 2 (current, bright)            │  │
 *  │  └──────────────────────────────────────────────┘  │
 *  │  [▶/■ Start/Stop]  [A+] [A-]  [↕ Scroll]          │  ← Control bar
 *  └────────────────────────────────────────────────────┘
 */
private enum class ActivePopup { NONE, LANGUAGE, MIC }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CaptionsScreen(
    viewModel: CaptionsViewModel
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    var activePopup by remember { mutableStateOf(ActivePopup.NONE) }

    // Auto-scroll to bottom when new captions arrive or current line updates
    LaunchedEffect(uiState.captionLines.size, uiState.currentLine) {
        if (uiState.autoScroll && uiState.captionLines.isNotEmpty()) {
            listState.animateScrollToItem(uiState.captionLines.size - 1)
        }
    }

    // Initial focus target
    val startStopFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        startStopFocusRequester.requestFocus()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Background)
    ) {

        // ── Top status bar ───────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 40.dp, vertical = 20.dp)
                .align(Alignment.TopStart),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ConnectionStatusIndicator(
                isOk = uiState.connectionOk,
                isRecording = uiState.isRecording,
                latencyMs = uiState.latencyMs
            )

            TvFocusButton(
                text    = "${uiState.selectedLanguage.displayName} ▾",
                onClick = { activePopup = ActivePopup.LANGUAGE },
                enabled = !uiState.isRecording
            )

            TvFocusButton(
                text    = "${uiState.selectedDevice?.name ?: "Built-in Mic"} ▾",
                onClick = { activePopup = ActivePopup.MIC },
                enabled = !uiState.isRecording
            )
        }

        // ── Caption area ─────────────────────────────────────────────────────
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(bottom = 100.dp)   // leave room for control bar
        ) {
            // Error banner
            AnimatedVisibility(
                visible = uiState.errorMessage != null,
                enter   = fadeIn(),
                exit    = fadeOut()
            ) {
                uiState.errorMessage?.let { err ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 40.dp, vertical = 4.dp)
                            .background(
                                AppColors.Error.copy(alpha = 0.8f),
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text  = "⚠  $err",
                            color = Color.White,
                            fontSize = 18.sp
                        )
                    }
                }
            }

            // Phone mic connection info
            AnimatedVisibility(
                visible = uiState.remoteMicIp != null,
                enter   = fadeIn(),
                exit    = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 40.dp, vertical = 4.dp)
                        .background(
                            if (uiState.phoneConnected) Color(0xFF1B5E20).copy(alpha = 0.85f)
                            else Color(0xFF0D47A1).copy(alpha = 0.85f),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text  = if (uiState.phoneConnected)
                                    "Phone mic connected"
                                else
                                    "Open TV Mic app on phone → ${uiState.remoteMicIp}:$REMOTE_MIC_PORT",
                        color = Color.White,
                        fontSize = 18.sp
                    )
                }
            }

            // Caption history
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 80.dp, max = 320.dp)
                    .padding(horizontal = 40.dp)
                    .background(
                        AppColors.CaptionBackground,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                if (uiState.captionLines.isEmpty() && uiState.currentLine.isBlank()) {
                    Text(
                        text      = uiState.statusMessage,
                        color     = AppColors.OnSurface.copy(alpha = 0.5f),
                        fontSize  = uiState.fontSize.sp,
                        textAlign = TextAlign.Center,
                        modifier  = Modifier.align(Alignment.Center)
                    )
                } else {
                    Column {
                        LazyColumn(state = listState, modifier = Modifier.weight(1f, fill = false)) {
                            items(uiState.captionLines) { line ->
                                Text(
                                    text       = line,
                                    color      = AppColors.OnSurface.copy(alpha = 0.65f),
                                    fontSize   = uiState.fontSize.sp,
                                    fontWeight = FontWeight.Normal,
                                    modifier   = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                        if (uiState.currentLine.isNotBlank()) {
                            Text(
                                text       = uiState.currentLine,
                                color      = Color.White,
                                fontSize   = uiState.fontSize.sp,
                                fontWeight = FontWeight.Bold,
                                modifier   = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        // ── Control bar ──────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 40.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Start / Stop button
            TvFocusButton(
                text = if (uiState.isRecording) "■  Stop" else "▶  Start",
                onClick = { viewModel.toggleRecording() },
                isPrimary = true,
                modifier = Modifier.focusRequester(startStopFocusRequester)
            )

            Spacer(modifier = Modifier.weight(1f))

            // Font controls
            TvFocusButton(text = "A+", onClick = { viewModel.increaseFontSize() })
            TvFocusButton(text = "A−", onClick = { viewModel.decreaseFontSize() })

            // Auto-scroll toggle
            TvFocusButton(
                text = if (uiState.autoScroll) "↕ Auto" else "↕ Fixed",
                onClick = { viewModel.toggleAutoScroll() }
            )

            // Clear captions
            TvFocusButton(text = "✕ Clear", onClick = { viewModel.clearCaptions() })
        }

        // ── Dropdown overlays ────────────────────────────────────────────────
        when (activePopup) {
            ActivePopup.LANGUAGE -> DropdownOverlay(
                title     = "Select Language",
                onDismiss = { activePopup = ActivePopup.NONE }
            ) { firstItemModifier ->
                itemsIndexed(SupportedLanguage.entries.toList()) { index, lang ->
                    TvSelectableRow(
                        label      = lang.displayName,
                        isSelected = uiState.selectedLanguage == lang,
                        onClick    = {
                            viewModel.setLanguage(lang)
                            activePopup = ActivePopup.NONE
                        },
                        modifier   = if (index == 0) firstItemModifier else Modifier
                    )
                }
            }
            ActivePopup.MIC -> DropdownOverlay(
                title     = "Select Microphone",
                onDismiss = { activePopup = ActivePopup.NONE }
            ) { firstItemModifier ->
                if (uiState.availableDevices.isEmpty()) {
                    item {
                        Text(
                            text     = "No external devices found. Using default microphone.",
                            color    = AppColors.OnSurface.copy(alpha = 0.6f),
                            fontSize = 20.sp,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                } else {
                    itemsIndexed(uiState.availableDevices) { index, device ->
                        TvSelectableRow(
                            label      = device.name,
                            isSelected = uiState.selectedDevice?.id == device.id,
                            onClick    = {
                                viewModel.selectDevice(device)
                                activePopup = ActivePopup.NONE
                            },
                            modifier   = if (index == 0) firstItemModifier else Modifier
                        )
                    }
                }
            }
            ActivePopup.NONE -> Unit
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DropdownOverlay(
    title: String,
    onDismiss: () -> Unit,
    // Receiver is LazyListScope; firstItemModifier must be applied to the first row
    content: LazyListScope.(firstItemModifier: Modifier) -> Unit
) {
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val maxCardHeight = remember(screenHeight) { screenHeight * 0.6f }
    val firstItemFocusRequester = remember { FocusRequester() }

    BackHandler(onBack = onDismiss)

    LaunchedEffect(Unit) {
        firstItemFocusRequester.requestFocus()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000)),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(480.dp)
                .heightIn(max = maxCardHeight)
                .background(AppColors.Surface, RoundedCornerShape(16.dp))
                // Trap left/right D-pad so focus can't escape to background buttons
                .onPreviewKeyEvent { keyEvent ->
                    keyEvent.type == KeyEventType.KeyDown &&
                    (keyEvent.key == Key.DirectionLeft || keyEvent.key == Key.DirectionRight)
                }
                .padding(24.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text       = title,
                    color      = AppColors.OnBackground,
                    fontSize   = 24.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    content(Modifier.focusRequester(firstItemFocusRequester))
                }
            }
        }
    }
}
