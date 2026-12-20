package org.fossify.keyboard

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import org.fossify.keyboard.activities.SettingsActivity
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.CaptureDiagnostics.ContextDetectionSource
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldIdentityStatus
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine.PendingDeletion
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine.PendingImeEdit
import org.fossify.keyboard.models.InputHistorySession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class InstagramRapidSwitchAndSettingsTest {

    private lateinit var context: Context
    private val closedSessions = ArrayList<InputHistorySession>()
    private val closedDeletions = ArrayList<List<PendingDeletion>>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        closedSessions.clear()
        closedDeletions.clear()
        CaptureDiagnostics.clear()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = true
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 0L
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, deletions ->
            closedSessions.add(session)
            closedDeletions.add(deletions)
        }
    }

    @After
    fun tearDown() {
        InputHistoryDatabase.destroyInstance()
        InputHistoryRecordingEngine.resetForTests()
        CaptureDiagnostics.clear()
    }

    @Test
    fun rapidSwitch_snapchatToInstagram_ignoresStaleFinishInputFromSnapchat() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        val snapEditor = EditorInfo().apply {
            packageName = "com.snapchat.android"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            fieldId = 1001
            hintText = "Send a chat"
        }
        val igEditor = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            fieldId = 2002
            hintText = "Message..."
        }

        // 1. User types in Snapchat
        InputHistoryRecordingEngine.onStartInput(context, snapEditor, isCoordinatedAccessibility = true)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.snapchat.android",
            fieldKey = "snap_chat_input",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Send a chat",
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            fieldConfidence = 0.9f,
            windowId = 10
        )
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = "com.snapchat.android",
            fieldKey = "snap_chat_input",
            newText = "snap msg",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 8,
            selStart = 8,
            selEnd = 8,
            isPassword = false,
            isSensitive = false
        )
        assertEquals("snap msg", InputHistoryRecordingEngine.getLiveShadowText())

        // 2. User rapidly switches to Instagram DM composer
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.instagram.android",
            fieldKey = "ig_dm_composer",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Message...",
            fieldClassification = FieldClassification.DM_COMPOSER,
            fieldConfidence = 0.92f,
            fieldIdentityStatus = FieldIdentityStatus.VERIFIED,
            detectionSource = ContextDetectionSource.ACCESSIBILITY,
            windowId = 11
        )
        InputHistoryRecordingEngine.onStartInput(context, igEditor, isCoordinatedAccessibility = true)

        assertEquals(1, closedSessions.size)
        assertEquals("com.snapchat.android", closedSessions[0].app_package)
        assertEquals("snap msg", closedSessions[0].final_text)

        // 3. Delayed stale onFinishInput from Snapchat arrives AFTER Instagram attached
        InputHistoryRecordingEngine.onFinishInput(
            context = context,
            userDismissed = false,
            expectedPackage = "com.snapchat.android"
        )

        // Instagram session must remain active and record subsequent DM text
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = "com.instagram.android",
            fieldKey = "ig_dm_composer",
            newText = "dm from ig",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 10,
            selStart = 10,
            selEnd = 10,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 11
        )

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertEquals(2, closedSessions.size)
        assertEquals("com.instagram.android", closedSessions[1].app_package)
        assertEquals("dm from ig", closedSessions[1].final_text)
    }

    @Test
    fun instagramTypeNullRebindAndMissedAccessibilityText_recoversSuppressedImeEdits() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        val igNullShell = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_NULL
            fieldId = 0
            imeOptions = 0
        }
        val igComposer = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            fieldId = 3003
            hintText = "Message..."
        }

        // Accessibility attaches to Instagram, then IG fires a transient TYPE_NULL shell onStartInput
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.instagram.android",
            fieldKey = "ig_dm_field",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Message...",
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 20
        )
        InputHistoryRecordingEngine.onStartInput(context, igNullShell, isCoordinatedAccessibility = true)
        InputHistoryRecordingEngine.onStartInput(context, igComposer, isCoordinatedAccessibility = true)

        assertTrue(InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(context))

        // Accessibility drops TYPE_VIEW_TEXT_CHANGED on IG; IME records suppressed edits cleanly
        val now = System.currentTimeMillis()
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 500L
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("hello", now))
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Backspace(now + 10L))
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("p!", now + 20L))

        // Second TYPE_NULL transient rebind must not wipe pending edits
        InputHistoryRecordingEngine.onStartInput(context, igNullShell, isCoordinatedAccessibility = true)
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)

        // Flush on IME close / send promotes the suppressed keystrokes + backspace accurately
        InputHistoryRecordingEngine.flushPendingImeRecovery(context, actualFieldText = "hellp!")
        assertEquals("hellp!", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertEquals(1, closedSessions.size)
        assertEquals("com.instagram.android", closedSessions[0].app_package)
        assertEquals("hellp!o", closedSessions[0].final_text)
        assertTrue(closedDeletions[0].any { it.char_or_word == "o" })
    }

    @Test
    fun delayedEmptyAccessibilityAttachDuringFastImeTyping_preservesImeText() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        val igEditor = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            fieldId = 4004
            hintText = "Message..."
        }

        // Fast switch: IME starts before Accessibility has attached; user immediately types "hey"
        InputHistoryRecordingEngine.onStartInput(context, igEditor, isCoordinatedAccessibility = false)
        "hey".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("hey", InputHistoryRecordingEngine.getLiveShadowText())

        // Delayed pre-typing Accessibility focus snapshot arrives with stale empty text ""
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.instagram.android",
            fieldKey = "ig_fast_dm",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Message...",
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 30
        )

        // IME text must NOT be wiped or prematurely closed as STATUS_SENT
        assertEquals(0, closedSessions.size)
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertEquals("hey", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertEquals(1, closedSessions.size)
        assertEquals("hey", closedSessions[0].final_text)
    }

    @Test
    fun settingsActivity_searchCategoryFilteringAndTogglesWorkProperly() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()

        val searchInput = activity.findViewById<EditText>(R.id.settings_search_input)
        val searchClear = activity.findViewById<ImageButton>(R.id.settings_search_clear)
        val chipAll = activity.findViewById<Chip>(R.id.chip_category_all)
        val chipFeedback = activity.findViewById<Chip>(R.id.chip_category_feedback)
        val cardLayout = activity.findViewById<MaterialCardView>(R.id.settings_card_layout)
        val cardKeypress = activity.findViewById<MaterialCardView>(R.id.settings_card_keypress)
        val vibrateHolder = activity.findViewById<View>(R.id.settings_vibrate_on_keypress_holder)
        val hapticHolder = activity.findViewById<View>(R.id.settings_haptic_strength_holder)
        val personaliseHolder = activity.findViewById<View>(R.id.settings_personalise_touch_holder)
        val resetTouchHolder = activity.findViewById<View>(R.id.settings_reset_touch_data_holder)
        val autoSyncHolder = activity.findViewById<View>(R.id.settings_auto_sync_material_you_holder)
        val customizeColorsHolder = activity.findViewById<View>(R.id.settings_color_customization_holder)
        val emptyState = activity.findViewById<View>(R.id.settings_search_empty_state)

        assertNotNull(searchInput)
        assertTrue(cardLayout.isVisible)
        assertTrue(cardKeypress.isVisible)
        assertFalse(emptyState.isVisible)

        // Filter by Feedback category chip
        chipFeedback.performClick()
        assertFalse(cardLayout.isVisible)
        assertTrue(cardKeypress.isVisible)

        // Reset to All category
        chipAll.performClick()
        assertTrue(cardLayout.isVisible)
        assertTrue(cardKeypress.isVisible)

        // Search for "vibrate"
        searchInput.setText("vibrate")
        assertTrue(searchClear.isVisible)
        assertTrue(vibrateHolder.isVisible)
        assertFalse(cardLayout.isVisible)
        assertFalse(emptyState.isVisible)

        // Non-matching search triggers empty state
        searchInput.setText("zzzz_nonexistent_setting_xyz")
        assertTrue(emptyState.isVisible)

        // Clear search restores sections
        searchClear.performClick()
        assertEquals("", searchInput.text.toString())
        assertFalse(emptyState.isVisible)
        assertTrue(cardLayout.isVisible)
        assertTrue(vibrateHolder.isVisible)

        // Toggle vibrateOnKeypress and verify conditional hapticStrength row visibility updates
        val initialVibrate = activity.config.vibrateOnKeypress
        vibrateHolder.performClick()
        assertEquals(!initialVibrate, activity.config.vibrateOnKeypress)
        assertEquals(!initialVibrate, hapticHolder.isVisible)

        // Toggle personaliseTouch and verify conditional resetTouchData row visibility updates
        val initialPersonalise = activity.config.personaliseTouch
        personaliseHolder.performClick()
        assertEquals(!initialPersonalise, activity.config.personaliseTouch)
        assertEquals(!initialPersonalise, resetTouchHolder.isVisible)

        // Toggle autoSyncMaterialYou and verify color customization visibility flips cleanly
        val initialAutoSync = activity.config.autoSyncMaterialYou
        autoSyncHolder.performClick()
        assertEquals(!initialAutoSync, activity.config.autoSyncMaterialYou)
        assertEquals(initialAutoSync, customizeColorsHolder.isVisible)
    }
}
