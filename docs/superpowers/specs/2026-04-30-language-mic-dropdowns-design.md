# Language & Mic Dropdown Design — Main Screen

**Date:** 2026-04-30  
**Status:** Approved

## Summary

Move language selection and microphone selection from the Settings screen onto the main `CaptionsScreen`. Remove the Settings button entirely. Both selectors appear as dropdown buttons in the top bar; clicking either opens a scrollable popup overlay. Both are disabled while recording is active.

---

## Top Bar Layout

**Before:**
```
[● Status]    Hindi    [⚙ Settings]
```

**After:**
```
[● Live · 45ms]    [Hindi ▾]    [Built-in Mic ▾]
```

- `ConnectionStatusIndicator` stays on the left (unchanged).
- Language button: shows current language full name + `▾` suffix. Uses `TvFocusButton` style.
- Mic button: shows current device name + `▾` suffix. Uses `TvFocusButton` style.
- Settings button: **removed**.
- When `isRecording == true`: both buttons rendered at 40% alpha, `enabled = false`. D-pad and touch interaction blocked.

---

## Popup Overlay

Triggered by clicking either dropdown button. Rendered as a full-screen `Box` layered over the caption content.

**Structure:**
```
┌─────────── full-screen scrim (0xCC000000) ────────────┐
│                                                        │
│        ┌────── centered card (0xFF1A1A1A) ──────┐     │
│        │  "Select Language" / "Select Mic"       │     │
│        │  ─────────────────────────────────────  │     │
│        │  ○ Hindi          ✓ (selected)          │     │
│        │  ○ Tamil                                │     │
│        │  ○ Telugu                               │     │
│        │  ○ Bengali                              │     │
│        │    ... (scrollable, max 60% screen h)   │     │
│        └────────────────────────────────────────┘     │
│                                                        │
└────────────────────────────────────────────────────────┘
```

- Scrim click → dismiss popup.
- Back key (TV remote) → dismiss popup.
- Selecting an item → calls `viewModel.setLanguage()` / `viewModel.selectDevice()` → dismiss popup.
- Only one popup open at a time. State: `enum ActivePopup { NONE, LANGUAGE, MIC }` as a `remember` in `CaptionsScreen`.
- List items use existing `TvSelectableRow` component.
- Card width: 480dp, max height: 60% of screen height.

---

## State & ViewModel

No new ViewModel state required. All fields already exist in `CaptionsUiState`:

| Field | Used for |
|---|---|
| `selectedLanguage` | Language button label + checkmark in list |
| `availableDevices` | Mic popup list entries |
| `selectedDevice` | Mic button label + checkmark in list |
| `isRecording` | Disables both buttons |

Existing methods called on selection:
- `viewModel.setLanguage(SupportedLanguage)`
- `viewModel.selectDevice(AudioInputDevice)`

---

## Files Changed

| File | Change |
|---|---|
| `ui/screens/CaptionsScreen.kt` | Rework top bar; add `ActivePopup` state; add popup overlay composable |
| `ui/screens/SettingsScreen.kt` | **Delete** |
| Navigation / `MainActivity.kt` | Remove Settings destination and any nav calls to it |

---

## Out of Scope

- Font size controls remain on the bottom control bar (no change).
- `TvComponents.kt` unchanged — reuse existing `TvFocusButton` and `TvSelectableRow`.
- No changes to audio pipeline, ViewModel logic, or STT integration.
- `CHUNK_SIZE_MS = 200` config change is a separate concern, already applied.
