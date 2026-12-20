# Manual Reproduction Script: Scenario #06 - Notification Quick Reply

## Goal
Verify attribution and confidence scoring when replying to a message directly from the Android SystemUI Notification shade inline reply box.

## Device & Environment
- **Device**: Android 15 / Nothing A001T
- **IME Version**: Fossify Keyboard (Debug build with Input History Recording Engine)

## Steps to Reproduce
1. Receive an incoming message from WhatsApp (`com.whatsapp`).
2. Pull down the Android system notification shade.
3. Tap "Reply" on the WhatsApp notification item.
4. Type "Thanks for the update!" into the SystemUI inline reply input field.
5. Tap "Send" button in the notification.

## Expected Results
1. `InputHistoryRecordingEngine` captures the `EditorInfo` from `com.android.systemui`.
2. `AttributionResolver` detects `com.android.systemui` as a system host.
3. `AttributionResolver` checks `RecentPackageRing` and finds `com.whatsapp` captured within the 10-second window.
4. Recorded session fields:
   - `app_package`: `com.whatsapp` (resolved target package)
   - `attribution_confidence`: `0.8f` (Medium confidence)
   - `attribution_evidence`: `["system_host", "recent_pkg:com.whatsapp"]`
   - `status`: `SENT`
5. On the keyboard, no intrusive modal pops up during typing.
