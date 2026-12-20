# Manual Reproduction Script: Scenario #17 - Uncertain Recognition Non-Blocking

## Goal
Verify that when an editor package is unknown, low-confidence (< 0.5f), or floating without a recent package match, typing continues smoothly with zero blocking dialogs or interrupting popups.

## Device & Environment
- **Device**: Android 15 / Nothing A001T
- **IME Version**: Fossify Keyboard (Debug build with Input History Recording Engine)

## Steps to Reproduce
1. Launch an obscure third-party floating overlay input or simulated window where `EditorInfo.packageName` is empty or generic system host without recent app ring matches.
2. Focus the text field.
3. Rapidly type a paragraph of text: "Testing non-blocking typing under low confidence attribution."

## Expected Results
1. Typing performance is completely unhindered with 0ms UI latency or input lag.
2. Zero modal dialogs, blocking popups, or permission prompts interrupt the user during keypresses.
3. An optional grey/orange "unattributed" pill badge is rendered asynchronously in the keyboard toolbar containing an "Assign app" button.
4. The user can tap "Assign app" later at their convenience via `AppPickerActivity`.
