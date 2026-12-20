# Fossify Keyboard

<img alt="Logo" src="graphics/icon.webp" width="120" />

<a href="https://play.google.com/store/apps/details?id=org.fossify.keyboard"><img alt='Get it on Google Play' src='https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png' height=80/></a> <a href="https://f-droid.org/packages/org.fossify.keyboard/"><img src="https://fdroid.gitlab.io/artwork/badge/get-it-on-en.svg" alt="Get it on F-Droid" height=80/></a> <a href="https://apt.izzysoft.de/fdroid/index/apk/org.fossify.keyboard"><img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png" alt="Get it on IzzyOnDroid" height=80/></a>

Introducing Fossify Keyboard – your go-to solution for effortless and efficient typing. Experience a seamless typing experience designed to cater to all your needs, whether chatting with friends or inserting texts, numbers, or symbols.

**📶 OFFLINE FUNCTIONALITY:**    
Fossify Keyboard operates entirely offline without internet permission, allowing you to use it anytime, anywhere, without needing an internet connection. This also provides you with more privacy, security, and stability compared to other keyboards that connect to the internet.

**🌐 MULTIPLE LANGUAGES AND LAYOUTS:**    
Choose from a wide variety of languages and keyboard layouts. Fossify Keyboard supports multiple languages, making it easy for you to switch and type in your preferred language effortlessly.

**📋 HANDY CLIPBOARD:**    
Create clips and pin frequently used ones for easy access. This feature allows you to insert your most-used texts quickly, saving you time and effort.

**📳 CUSTOMIZABLE SETTINGS:**    
Tailor your typing experience by toggling vibrations, popups on key presses, and selecting your preferred language from the list of supported ones. Personalize your keyboard settings to suit your preferences.

**🌙 MATERIAL DESIGN AND DARK THEME:**    
Enjoy a sleek, modern design with a default dark theme. Fossify Keyboard offers a visually appealing and comfortable user experience, making typing a pleasure.

**🔒 PRIVACY AND SECURITY:**    
Your privacy is our top priority. Fossify Keyboard does not collect or share any user information with third parties. Experience peace of mind knowing your typing activity remains private and secure.

**🎨 CUSTOMIZABLE COLORS:**    
Personalize your keyboard with customizable colors. Fossify Keyboard allows you to choose and adjust colors to match your style and preferences.

**🌐 OPEN-SOURCE TRANSPARENCY:**    
Fossify Keyboard is fully open-source, providing you with transparency and security. You have access to the source code for audits, ensuring a trustworthy and reliable typing tool.

Experience typing like never before – efficient, personalized, and secure. Download Fossify Keyboard now and elevate your typing experience.

➡️ Explore more Fossify apps: https://www.fossify.org    
➡️ Open-Source Code: https://www.github.com/FossifyOrg    
➡️ Join the community on Reddit: https://www.reddit.com/r/Fossify    
➡️ Connect on Telegram: https://t.me/Fossify    

<div align="center">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png" width="30%">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_en-US.png" width="30%">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png" width="30%">
</div>

## Input Path Verification

| # | Input Path | Method / Action | Resulting Event Path | Composite Session Key Format | Status |
|---|---|---|---|---|---|
| 1 | Standard Keystroke | `onKeystroke("a")` | `onKeystroke` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 2 | Backspace | `onBackspace()` | `onBackspace` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 3 | Word-Delete Gesture | `onWordDeleted(5)` | `onWordDeleted` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 4 | Suggestion Bar Accept | `onReplaceBeforeCursor(3, "hello ")` | `onReplaceBeforeCursor` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 5 | Space Autocorrect | `onReplaceBeforeCursor(4, "the ")` | `onReplaceBeforeCursor` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 6 | Autocorrect Reversal | `onReplaceBeforeCursor(4, "teh")` | `onReplaceBeforeCursor` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 7 | Double-Space Period | `onReplaceBeforeCursor(1, ". ")` | `onReplaceBeforeCursor` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 8 | Vietnamese Telex | `onReplaceBeforeCursor(1, "ệ")` | `onReplaceBeforeCursor` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 9 | Swipe Input | `onKeystroke("quick")` | `onKeystroke` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 10 | Emoji Insert | `onKeystroke("😊")` | `onKeystroke` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 11 | Clipboard Chip Insert | `onExternalInsert("copied")` | `onExternalInsert` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 12 | System Paste | `onExternalInsert("pasted")` | `onExternalInsert` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 13 | Voice Input | `onExternalInsert("voice")` | `onExternalInsert` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 14 | Enter / IME Action | `onActionOrEnter(...)` | `onActionOrEnter` | `(userId, packageName, fieldFingerprint)` | **PASS (GAP RECORDED)** |
| 15 | Cut / Select-All Delete | `onSelectionDeleted(13)` | `onSelectionReplaced` | `(userId, packageName, fieldFingerprint)` | **PASS** |
| 16 | Cursor Move | `onCursorMoved(2)` | `onCursorMoved` | `(userId, packageName, fieldFingerprint)` | **PASS** |



