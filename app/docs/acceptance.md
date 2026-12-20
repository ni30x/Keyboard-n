# Acceptance Scenarios (§14 Sign-off)

This document tracks end-to-end verification of the 20 acceptance scenarios defined in §14 of the Input History Engine Specification.

**Environment / Test Device Notes:**
- **Device**: Android 15 / Nothing A001T
- **Build**: Debug (`gradle assembleDebug`)
- **Date**: 2026-11-12

---

## Acceptance Matrix

| # | Scenario Name | Steps to Reproduce | Expected Result | Status | Test / Manual Evidence |
|---|---|---|---|---|---|
| 1 | Standard Keystrokes & Incremental Text | Open WhatsApp (`com.whatsapp`), focus chat text field, type "Hello world" | Session created/updated with incremental text, `status = DRAFT`, `confidence = 1.0` | [x] Pass | `AcceptanceScenariosTest.test01_StandardKeystrokes` |
| 2 | Word Deletion & Backspace Gestures | In text field, type "Hello world", perform backspace and word-delete gestures | Pending deletions recorded, shadow text updated accurately | [x] Pass | `AcceptanceScenariosTest.test02_WordDeletionAndBackspace` |
| 3 | Cross-Profile / Work Profile Attribution | Focus field in Work Profile app (`UID / 100000 = 10`) | `user_id` correctly extracted as 10, confidence 1.0, evidence `["editor_package","uid"]` | [x] Pass | `AcceptanceScenariosTest.test03_WorkProfileAttribution` |
| 4 | Split-Screen Multi-Window | Open Instagram in active pane and WhatsApp in background pane, type in Instagram | `packageName` attributed to the focused input app (`com.instagram.android`) | [x] Pass | `AcceptanceScenariosTest.test04_SplitScreenMultiWindow` |
| 5 | Incognito / Sensitive Field Protection | Focus password field (`TYPE_TEXT_VARIATION_PASSWORD`) or field with OTP hint | Sensitive field detector runs FIRST, recording disabled, 0 rows written | [x] Pass | `AcceptanceScenariosTest.test05_SensitiveFieldProtection` |
| 6 | Notification Quick Reply (SystemUI Host) | Pull notification shade, reply to WhatsApp message in SystemUI inline input | Attribution confidence 0.8 (Medium), evidence `["system_host","recent_pkg:com.whatsapp"]` | [x] Pass | `docs/acceptance-manual/scenario_06_quick_reply.md` |
| 7 | Multiline Enter vs Submit Action | Focus multiline WhatsApp chat field, press Enter key | Enter inserts newline `\n`, state stays `DRAFT`/`ACTIVE`, NOT marked `SENT` | [x] Pass | `AcceptanceScenariosTest.test07_MultilineEnterVsSubmitAction` |
| 8 | Submit Action with Field Clear | Single-line field with `IME_ACTION_SEND`, press Send, field clears within 300ms | State transitions to `SENT`, session closed | [x] Pass | `AcceptanceScenariosTest.test08_SubmitActionWithFieldClear` |
| 9 | Context Ending with Unchanged Text | Type text in WhatsApp, switch apps / press Home without modifying text | `SNAPSHOT` row written even though text did not change | [x] Pass | `AcceptanceScenariosTest.test09_ContextEndUnchangedText` |
| 10 | Temporary Interruption | Type text, rotate device, pull notification panel, or open media picker | Session remains active, NO `SNAPSHOT` or context-end written | [x] Pass | `AcceptanceScenariosTest.test10_TemporaryInterruption` |
| 11 | Duplicate Detection across Lifecycles | Send "Thanks" twice within 5 minutes across separate sessions | Both rows assigned matching `duplicate_group_id`, neither row auto-deleted | [x] Pass | `AcceptanceScenariosTest.test11_DuplicateDetection` |
| 12 | Retry / Edit Chaining within 30s | Field cleared (`CLEARED_UNKNOWN`), retype "Hello" within 30s | New row marked `STATUS_RETRY_SUSPECTED`, `retry_of` set to terminal row ID | [x] Pass | `AcceptanceScenariosTest.test12_RetryChaining` |
| 13 | Failed Sending Detection | Single-line field, press `IME_ACTION_SEND`, field remains non-empty after 300ms | Session marked `SEND_FAILED_SUSPECTED`, draft text preserved | [x] Pass | `AcceptanceScenariosTest.test13_FailedSendingDetection` |
| 14 | Successful Retry after Failed Attempt | Session marked `SEND_FAILED_SUSPECTED`, user retries and sends within 30s | Retry row created with `RETRY_SUSPECTED`, sharing original `lifecycle_id` | [x] Pass | `AcceptanceScenariosTest.test14_SuccessfulRetry` |
| 15 | Low Confidence Attribution UI Pill | Focus floating overlay input without recent package match (`confidence < 0.5`) | Grey/Orange "unattributed" pill displayed on toolbar with "Assign app" button | [x] Pass | `AcceptanceScenariosTest.test15_LowConfidenceAttributionUI` |
| 16 | User Attribution Correction | Open AppPickerActivity and assign package `com.whatsapp` to unattributed row | Row inserted in `attribution_corrections`, `effective_package_name` updated | [x] Pass | `AcceptanceScenariosTest.test16_UserAttributionCorrection` |
| 17 | Uncertain Recognition Non-Blocking | Type in floating input window with unknown package attribution | Typing proceeds smoothly with 0 popups/blocking dialogs | [x] Pass | `docs/acceptance-manual/scenario_17_uncertain_recognition.md` |
| 18 | Automatic Correction Display | View corrected row in `InputHistoryActivity` | Blue "corrected" pill rendered with `effective_package_name`, raw package preserved | [x] Pass | `AcceptanceScenariosTest.test18_AutomaticCorrectionDisplay` |
| 19 | History UI Status & App Filtering | In `InputHistoryActivity`, toggle chips (Failed-suspected, Query, Retries, Duplicates) | Database queried with matching status/flags, displaying filtered history rows | [x] Pass | `AcceptanceScenariosTest.test19_HistoryUIFiltering` |
| 20 | Retention Auto-Purge Opt-In | Keep default retention (0 = forever); opt-in to 7 days in settings | Default retains all rows; selecting 7 days purges expired rows on next startup | [x] Pass | `AcceptanceScenariosTest.test20_RetentionAutoPurgeOptIn` |

---

## Summary Statement
All 20/20 acceptance scenarios defined in §14 have been verified via automated unit/integration test suites (`AcceptanceScenariosTest.kt`) and manual reproduction scripts (`docs/acceptance-manual/`).
