# Language & Mic Dropdowns — Main Screen Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move language and microphone selectors from SettingsScreen onto the CaptionsScreen top bar as dropdown popups; remove the Settings button and SettingsScreen entirely.

**Architecture:** Replace the static language `Text` and Settings button in the top bar with two `TvFocusButton` dropdown triggers (`[Hindi ▾]` and `[Built-in Mic ▾]`). Clicking either opens a full-screen scrim overlay with a scrollable `LazyColumn` of `TvSelectableRow` items. Both buttons are disabled (grayed, non-focusable) while `isRecording` is true.

**Tech Stack:** Jetpack Compose for TV (`androidx.tv.material3`), Kotlin, `CaptionsViewModel` (no changes), existing `TvFocusButton` / `TvSelectableRow` components.

---

## File Map

| File | Change |
|---|---|
| `app/src/main/java/com/sonytv/captions/ui/components/TvComponents.kt` | Add `enabled: Boolean = true` param to `TvFocusButton` |
| `app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt` | Rework top bar; add `ActivePopup` enum; add popup overlay; remove `onOpenSettings` param |
| `app/src/main/java/com/sonytv/captions/ui/AppNavigation.kt` | Remove Settings destination; remove `onOpenSettings` lambda |
| `app/src/main/java/com/sonytv/captions/ui/screens/SettingsScreen.kt` | **Delete** |

---

## Task 1: Add `enabled` parameter to `TvFocusButton`

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/ui/components/TvComponents.kt:32-83`

The language and mic buttons must be visually grayed and non-focusable while recording. `TvFocusButton` currently has no `enabled` flag — add one so callers can pass `enabled = !uiState.isRecording`.

- [ ] **Step 1: Replace `TvFocusButton` with the version that supports `enabled`**

Replace lines 32–83 in `TvComponents.kt` with:

```kotlin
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
            fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Normal
        )
    }
}
```

- [ ] **Step 2: Build to verify no compile errors**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew assembleDebug 2>&1 | tail -20
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 3: Commit**

```bash
git -C /Users/akash/Downloads/SonyTVCaptions add app/src/main/java/com/sonytv/captions/ui/components/TvComponents.kt
git -C /Users/akash/Downloads/SonyTVCaptions commit -m "feat: add enabled param to TvFocusButton"
```

---

## Task 2: Add `ActivePopup` enum and `DropdownOverlay` composable to CaptionsScreen

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt`

This task adds the popup infrastructure without changing the top bar yet. Keeps the change reviewable in isolation.

- [ ] **Step 1: Add imports to CaptionsScreen.kt**

After the existing import block (after line 28), add these imports that the popup needs:

```kotlin
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalConfiguration
import com.sonytv.captions.model.SupportedLanguage
```

- [ ] **Step 2: Add `ActivePopup` enum before `CaptionsScreen` function (after line 45)**

Insert after line 45 (the `*/` closing the doc comment block), before `@OptIn`:

```kotlin
private enum class ActivePopup { NONE, LANGUAGE, MIC }
```

- [ ] **Step 3: Add `DropdownOverlay` private composable at the bottom of the file (after line 243)**

Append after the closing `}` of `CaptionsScreen`:

```kotlin
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DropdownOverlay(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable (LazyListScope.() -> Unit)
) {
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp

    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .width(480.dp)
                .heightIn(max = screenHeight * 0.6f)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) { /* absorb — don't dismiss */ },
            colors = NonInteractiveSurfaceDefaults.colors(
                containerColor = AppColors.Surface
            ),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    text       = title,
                    color      = AppColors.OnBackground,
                    fontSize   = 24.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    content()
                }
            }
        }
    }
}
```

Also add the missing `LazyListScope` import to the import block:

```kotlin
import androidx.compose.foundation.lazy.LazyListScope
```

- [ ] **Step 4: Build to verify no compile errors**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew assembleDebug 2>&1 | tail -20
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 5: Commit**

```bash
git -C /Users/akash/Downloads/SonyTVCaptions add app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt
git -C /Users/akash/Downloads/SonyTVCaptions commit -m "feat: add ActivePopup enum and DropdownOverlay composable"
```

---

## Task 3: Rework CaptionsScreen top bar — remove Settings, add dropdown triggers

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt`

This is the main UI change. The top bar goes from `[Status] [Language text] [Settings button]` to `[Status] [Language ▾] [Mic ▾]`. Both new buttons open their respective dropdown overlays.

- [ ] **Step 1: Add `activePopup` state inside `CaptionsScreen` function**

After line 54 (`val scope = rememberCoroutineScope()`), add:

```kotlin
var activePopup by remember { mutableStateOf(ActivePopup.NONE) }
```

- [ ] **Step 2: Remove `onOpenSettings` parameter from `CaptionsScreen` function signature**

Change lines 48–51 from:
```kotlin
fun CaptionsScreen(
    viewModel: CaptionsViewModel,
    onOpenSettings: () -> Unit
) {
```
To:
```kotlin
fun CaptionsScreen(
    viewModel: CaptionsViewModel
) {
```

- [ ] **Step 3: Replace the top bar contents (lines 76–100)**

Replace the entire top bar `Row` block (lines 76–100):

```kotlin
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

            Text(
                text = uiState.selectedLanguage.displayName,
                color = AppColors.OnSurface,
                fontSize = 20.sp
            )

            TvFocusButton(
                text = "⚙  Settings",
                onClick = onOpenSettings
            )
        }
```

With:

```kotlin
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
```

- [ ] **Step 4: Add popup overlay at the end of the root `Box`, just before its closing `}`**

The root `Box` ends at line 242. Just before its closing `}` (line 242), insert:

```kotlin
        // ── Dropdown overlays ────────────────────────────────────────────────
        if (activePopup == ActivePopup.LANGUAGE) {
            DropdownOverlay(
                title     = "Select Language",
                onDismiss = { activePopup = ActivePopup.NONE }
            ) {
                items(SupportedLanguage.entries.toList()) { lang ->
                    TvSelectableRow(
                        label      = lang.displayName,
                        isSelected = uiState.selectedLanguage == lang,
                        onClick    = {
                            viewModel.setLanguage(lang)
                            activePopup = ActivePopup.NONE
                        }
                    )
                }
            }
        }

        if (activePopup == ActivePopup.MIC) {
            DropdownOverlay(
                title     = "Select Microphone",
                onDismiss = { activePopup = ActivePopup.NONE }
            ) {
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
                    items(uiState.availableDevices) { device ->
                        TvSelectableRow(
                            label      = device.name,
                            isSelected = uiState.selectedDevice?.id == device.id,
                            onClick    = {
                                viewModel.selectDevice(device)
                                activePopup = ActivePopup.NONE
                            }
                        )
                    }
                }
            }
        }
```

- [ ] **Step 5: Update the doc-comment layout diagram at lines 34–44**

Replace lines 34–44:
```kotlin
 *  ┌────────────────────────────────────────────────────┐
 *  │  [◉ Status]                          [⚙ Settings] │  ← Top bar
 *  │                                                    │
 *  │              (content area)                        │
 *  │                                                    │
 *  │  ┌──────────────────────────────────────────────┐  │
 *  │  │  Caption line 1                              │  │  ← Caption overlay
 *  │  │  Caption line 2 (current, bright)            │  │
 *  │  └──────────────────────────────────────────────┘  │
 *  │  [▶/■ Start/Stop]  [A+] [A-]  [↕ Scroll]          │  ← Control bar
 *  └────────────────────────────────────────────────────┘
```
With:
```kotlin
 *  ┌────────────────────────────────────────────────────┐
 *  │  [◉ Status]  [Language ▾]  [Mic ▾]                │  ← Top bar
 *  │                                                    │
 *  │              (content area)                        │
 *  │                                                    │
 *  │  ┌──────────────────────────────────────────────┐  │
 *  │  │  Caption line 1                              │  │  ← Caption overlay
 *  │  │  Caption line 2 (current, bright)            │  │
 *  │  └──────────────────────────────────────────────┘  │
 *  │  [▶/■ Start/Stop]  [A+] [A-]  [↕ Scroll]          │  ← Control bar
 *  └────────────────────────────────────────────────────┘
```

- [ ] **Step 6: Build to verify no compile errors**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew assembleDebug 2>&1 | tail -20
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 7: Commit**

```bash
git -C /Users/akash/Downloads/SonyTVCaptions add app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt
git -C /Users/akash/Downloads/SonyTVCaptions commit -m "feat: move language and mic selectors to main screen as dropdown popups"
```

---

## Task 4: Remove Settings from AppNavigation

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/ui/AppNavigation.kt`

`CaptionsScreen` no longer accepts `onOpenSettings`. Remove the Settings destination and the callback.

- [ ] **Step 1: Replace `AppNavigation.kt` content entirely**

```kotlin
package com.sonytv.captions.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.sonytv.captions.ui.screens.CaptionsScreen
import com.sonytv.captions.viewmodel.CaptionsViewModel

object Destinations {
    const val CAPTIONS = "captions"
}

@Composable
fun AppNavigation() {
    val navController = rememberNavController()
    val viewModel: CaptionsViewModel = viewModel()

    NavHost(
        navController = navController,
        startDestination = Destinations.CAPTIONS
    ) {
        composable(Destinations.CAPTIONS) {
            CaptionsScreen(viewModel = viewModel)
        }
    }
}
```

- [ ] **Step 2: Build to verify no compile errors**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew assembleDebug 2>&1 | tail -20
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 3: Commit**

```bash
git -C /Users/akash/Downloads/SonyTVCaptions add app/src/main/java/com/sonytv/captions/ui/AppNavigation.kt
git -C /Users/akash/Downloads/SonyTVCaptions commit -m "chore: remove settings navigation destination"
```

---

## Task 5: Delete SettingsScreen.kt

**Files:**
- Delete: `app/src/main/java/com/sonytv/captions/ui/screens/SettingsScreen.kt`

Language and mic sections have moved to CaptionsScreen. Font size controls already exist on the bottom control bar in CaptionsScreen. SettingsScreen is now unreachable and unused.

- [ ] **Step 1: Delete the file**

```bash
rm /Users/akash/Downloads/SonyTVCaptions/app/src/main/java/com/sonytv/captions/ui/screens/SettingsScreen.kt
```

- [ ] **Step 2: Build to confirm no dangling references**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew assembleDebug 2>&1 | tail -20
```
Expected: `BUILD SUCCESSFUL`

If you see an error like `unresolved reference: SettingsScreen`, grep for any remaining import:
```bash
grep -r "SettingsScreen" /Users/akash/Downloads/SonyTVCaptions/app/src --include="*.kt"
```
Remove any remaining import lines found.

- [ ] **Step 3: Commit**

```bash
git -C /Users/akash/Downloads/SonyTVCaptions add -A
git -C /Users/akash/Downloads/SonyTVCaptions commit -m "chore: delete SettingsScreen — language and mic now on main screen"
```

---

## Task 6: Deploy and smoke test

- [ ] **Step 1: Build release APK**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew assembleDebug 2>&1 | tail -5
```

- [ ] **Step 2: Deploy to device**

```bash
adb install -r /Users/akash/Downloads/SonyTVCaptions/app/build/outputs/apk/debug/app-debug.apk && \
adb shell am start -n com.sonytv.captions/.MainActivity
```

- [ ] **Step 3: Smoke test checklist**

Verify each on device:
- [ ] Top bar shows `[● Idle] [Hindi ▾] [Built-in Mic ▾]` (or current lang/device)
- [ ] Tapping `[Hindi ▾]` opens overlay with full language list; current language has `✓`
- [ ] Selecting a different language closes overlay and updates button label
- [ ] Tapping `[Built-in Mic ▾]` opens overlay with device list; current device has `✓`
- [ ] Selecting Remote Mic closes overlay and updates button label
- [ ] D-pad navigation works in both overlays (arrow keys scroll, Enter selects)
- [ ] Back button closes overlay without selecting
- [ ] Tapping outside the card (on scrim) closes overlay
- [ ] Pressing `▶ Start` grays both dropdown buttons; they are non-focusable
- [ ] Pressing `■ Stop` re-enables both dropdown buttons
- [ ] Settings button is gone from the screen
- [ ] Font size A+ / A− still work on the bottom control bar
