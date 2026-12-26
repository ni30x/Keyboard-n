package org.fossify.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.AppLogManager
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.CaptureDiagnostics.ContextDetectionSource
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldIdentityStatus
import org.fossify.keyboard.helpers.HistoryBackupManager
import org.fossify.keyboard.helpers.ImeFieldMetadata
import org.fossify.keyboard.helpers.InputContextDisplayHelper
import org.fossify.keyboard.helpers.InputContextExtractor
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.RecipientConfidence
import org.fossify.keyboard.helpers.RecipientContext
import org.fossify.keyboard.helpers.RecipientSource
import org.fossify.keyboard.helpers.RecipientType
import org.fossify.keyboard.helpers.UiNodeSnapshot
import org.fossify.keyboard.helpers.WindowContextSnapshot
import org.fossify.keyboard.models.InputHistorySession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class FieldIdentityAndRecipientDetectionTest {

    private lateinit var context: Context
    private val closedSessions = ArrayList<InputHistorySession>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        closedSessions.clear()
        CaptureDiagnostics.clear()
        AppLogManager.clearLogs()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = true
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSessions.add(session)
        }
    }

    @After
    fun tearDown() {
        InputHistoryDatabase.destroyInstance()
        InputHistoryRecordingEngine.resetForTests()
        CaptureDiagnostics.clear()
        AppLogManager.clearLogs()
    }

    // 1. WhatsApp conversation with Alice (MESSAGE_COMPOSER + DISPLAY_NAME)
    @Test
    fun scenario01_whatsAppConversationWithAliceDetectsComposerAndRecipient() {
        val window = WindowContextSnapshot(
            packageName = "com.whatsapp",
            windowId = 10,
            windowHeightPx = 2000,
            focusedNodeIndex = 4,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, className = "android.widget.FrameLayout", topPx = 0, bottomPx = 2000),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.TextView",
                    viewIdResourceName = "com.whatsapp:id/conversation_contact_name",
                    text = "Alice",
                    topPx = 60,
                    bottomPx = 140
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isInsideScrollableList = true,
                    topPx = 180,
                    bottomPx = 1700
                ),
                UiNodeSnapshot(
                    nodeIndex = 3,
                    parentIndex = 2,
                    depth = 2,
                    className = "android.widget.TextView",
                    text = "See you soon!",
                    isInsideScrollableList = true,
                    topPx = 900,
                    bottomPx = 960
                ),
                UiNodeSnapshot(
                    nodeIndex = 4,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.EditText",
                    viewIdResourceName = "com.whatsapp:id/entry",
                    hintText = "Message",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                    isEditable = true,
                    isFocused = true,
                    isMultiLine = true,
                    topPx = 1820,
                    bottomPx = 1960
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null, timestamp = 1000L)
        assertEquals(FieldClassification.MESSAGE_COMPOSER, result.fieldType)
        assertEquals(FieldIdentityStatus.VERIFIED, result.identityStatus)
        assertEquals(ContextDetectionSource.ACCESSIBILITY, result.detectionSource)
        assertEquals(RecipientType.DISPLAY_NAME, result.recipientContext.recipientType)
        assertEquals("Alice", result.recipientContext.displayName)
        assertEquals(RecipientSource.EXPLICIT_RECIPIENT_NODE, result.recipientContext.source)
        assertEquals(RecipientConfidence.VERIFIED, result.recipientContext.confidence)
    }

    // 2. WhatsApp conversation switch Alice -> Bob splits into two isolated sessions
    @Test
    fun scenario02_whatsAppConversationSwitchSplitsSessionEvenWithSameComposerViewId() {
        val aliceRecipient = RecipientContext(
            recipientType = RecipientType.DISPLAY_NAME,
            displayName = "Alice",
            confidence = RecipientConfidence.VERIFIED,
            source = RecipientSource.EXPLICIT_RECIPIENT_NODE,
            lastVerifiedAt = 1000L
        )
        val bobRecipient = RecipientContext(
            recipientType = RecipientType.DISPLAY_NAME,
            displayName = "Bob",
            confidence = RecipientConfidence.VERIFIED,
            source = RecipientSource.EXPLICIT_RECIPIENT_NODE,
            lastVerifiedAt = 2000L
        )

        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "same_entry_key",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Message",
            fieldLabel = "Message",
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            fieldConfidence = 0.92f,
            viewIdName = "com.whatsapp:id/entry",
            inputType = InputType.TYPE_CLASS_TEXT,
            fieldIdentityStatus = FieldIdentityStatus.VERIFIED,
            detectionSource = ContextDetectionSource.ACCESSIBILITY,
            recipientContext = aliceRecipient,
            windowId = 10
        )
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "same_entry_key",
            newText = "Hi Alice",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 8,
            selStart = 8,
            selEnd = 8,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            recipientContext = aliceRecipient,
            windowId = 10
        )

        // Switch conversation to Bob (same package, same viewId / fieldKey)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "same_entry_key",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Message",
            fieldLabel = "Message",
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            fieldConfidence = 0.92f,
            viewIdName = "com.whatsapp:id/entry",
            inputType = InputType.TYPE_CLASS_TEXT,
            fieldIdentityStatus = FieldIdentityStatus.VERIFIED,
            detectionSource = ContextDetectionSource.ACCESSIBILITY,
            recipientContext = bobRecipient,
            windowId = 11
        )
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "same_entry_key",
            newText = "Hi Bob",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 6,
            selStart = 6,
            selEnd = 6,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            recipientContext = bobRecipient,
            windowId = 11
        )
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        assertEquals(2, closedSessions.size)
        assertEquals("Hi Alice", closedSessions[0].final_text)
        assertEquals("Alice", closedSessions[0].recipient_display_name)
        assertEquals("Hi Bob", closedSessions[1].final_text)
        assertEquals("Bob", closedSessions[1].recipient_display_name)
    }

    // 3. WhatsApp / messaging group chat extracts GROUP_TITLE and ignores "5 members" subtitle as title
    @Test
    fun scenario03_groupChatDetectsGroupTitleAndFiltersMemberCountSubtitle() {
        val window = WindowContextSnapshot(
            packageName = "com.whatsapp",
            windowId = 15,
            windowHeightPx = 2000,
            focusedNodeIndex = 3,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2000),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.TextView",
                    viewIdResourceName = "com.whatsapp:id/conversation_contact_name",
                    text = "Engineering Team",
                    topPx = 50,
                    bottomPx = 110
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.TextView",
                    viewIdResourceName = "com.whatsapp:id/conversation_contact_status",
                    text = "5 members",
                    topPx = 112,
                    bottomPx = 148
                ),
                UiNodeSnapshot(
                    nodeIndex = 3,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.EditText",
                    viewIdResourceName = "com.whatsapp:id/entry",
                    hintText = "Message",
                    isEditable = true,
                    isFocused = true,
                    topPx = 1800,
                    bottomPx = 1940
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(FieldClassification.MESSAGE_COMPOSER, result.fieldType)
        assertEquals(RecipientType.GROUP_TITLE, result.recipientContext.recipientType)
        assertEquals("Engineering Team", result.recipientContext.displayName)
    }

    // 4. Telegram chat with @username extracts username + display name
    @Test
    fun scenario04_telegramChatWithHandleDetectsUsernameAndDisplayName() {
        val window = WindowContextSnapshot(
            packageName = "org.telegram.messenger",
            windowId = 22,
            windowHeightPx = 2000,
            focusedNodeIndex = 3,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2000),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.TextView",
                    viewIdResourceName = "org.telegram.messenger:id/action_bar_title",
                    text = "David Kim",
                    topPx = 60,
                    bottomPx = 115
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.TextView",
                    text = "@david_kim",
                    topPx = 116,
                    bottomPx = 150
                ),
                UiNodeSnapshot(
                    nodeIndex = 3,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.EditText",
                    hintText = "Message",
                    isEditable = true,
                    isFocused = true,
                    topPx = 1820,
                    bottomPx = 1950
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(FieldClassification.MESSAGE_COMPOSER, result.fieldType)
        assertEquals(RecipientType.USERNAME, result.recipientContext.recipientType)
        assertEquals("David Kim", result.recipientContext.displayName)
        assertEquals("@david_kim", result.recipientContext.username)
    }

    // 5. Instagram DM classifies DM_COMPOSER and extracts recipient username
    @Test
    fun scenario05_instagramDmDetectsDmComposerAndAccountHandle() {
        val window = WindowContextSnapshot(
            packageName = "com.instagram.android",
            windowId = 31,
            windowHeightPx = 2000,
            focusedNodeIndex = 2,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2000),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.TextView",
                    viewIdResourceName = "com.instagram.android:id/thread_title",
                    text = "@maya_studio",
                    topPx = 80,
                    bottomPx = 140
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.EditText",
                    viewIdResourceName = "com.instagram.android:id/row_thread_composer_edittext",
                    hintText = "Message...",
                    isEditable = true,
                    isFocused = true,
                    isMultiLine = true,
                    topPx = 1810,
                    bottomPx = 1950
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(FieldClassification.DM_COMPOSER, result.fieldType)
        assertEquals(RecipientType.USERNAME, result.recipientContext.recipientType)
        assertEquals("@maya_studio", result.recipientContext.username)
    }

    // 6. Gmail distinguishes To / CC / BCC / Subject / Email Body and does not mistake Body/Subject for recipient
    @Test
    fun scenario06_gmailDistinguishesToCcBccSubjectAndBodyWithoutConfusingBodyForRecipient() {
        fun buildGmailWindow(focusedIdx: Int): WindowContextSnapshot = WindowContextSnapshot(
            packageName = "com.google.android.gm",
            windowId = 41,
            windowHeightPx = 2200,
            focusedNodeIndex = focusedIdx,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2200),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/to_content",
                    hintText = "To",
                    text = "sarah@company.com",
                    isEditable = true,
                    isFocused = focusedIdx == 1,
                    topPx = 180,
                    bottomPx = 240
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/cc",
                    hintText = "Cc",
                    text = "",
                    isEditable = true,
                    isFocused = focusedIdx == 2,
                    topPx = 260,
                    bottomPx = 320
                ),
                UiNodeSnapshot(
                    nodeIndex = 3,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/bcc",
                    hintText = "Bcc",
                    text = "",
                    isEditable = true,
                    isFocused = focusedIdx == 3,
                    topPx = 340,
                    bottomPx = 400
                ),
                UiNodeSnapshot(
                    nodeIndex = 4,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/subject",
                    hintText = "Subject",
                    text = "Quarterly roadmap review",
                    isEditable = true,
                    isFocused = focusedIdx == 4,
                    topPx = 420,
                    bottomPx = 490
                ),
                UiNodeSnapshot(
                    nodeIndex = 5,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/body",
                    hintText = "Compose email",
                    text = "Dear wrong@bodytext.org, see details",
                    isEditable = true,
                    isFocused = focusedIdx == 5,
                    isMultiLine = true,
                    topPx = 520,
                    bottomPx = 1400
                )
            )
        )

        val toResult = InputContextExtractor.extractContext(buildGmailWindow(1), null)
        val ccResult = InputContextExtractor.extractContext(buildGmailWindow(2), null)
        val bccResult = InputContextExtractor.extractContext(buildGmailWindow(3), null)
        val subjectResult = InputContextExtractor.extractContext(buildGmailWindow(4), null)
        val bodyResult = InputContextExtractor.extractContext(buildGmailWindow(5), null)

        assertEquals(FieldClassification.EMAIL_RECIPIENT_TO, toResult.fieldType)
        assertEquals(FieldClassification.EMAIL_RECIPIENT_CC, ccResult.fieldType)
        assertEquals(FieldClassification.EMAIL_RECIPIENT_BCC, bccResult.fieldType)
        assertEquals(FieldClassification.EMAIL_SUBJECT, subjectResult.fieldType)
        assertEquals(FieldClassification.EMAIL_BODY, bodyResult.fieldType)

        assertEquals(RecipientType.EMAIL_ADDRESS, bodyResult.recipientContext.recipientType)
        assertEquals("sarah@company.com", bodyResult.recipientContext.email)
        assertEquals(RecipientSource.RECIPIENT_FIELD_VALUE, bodyResult.recipientContext.source)
    }

    // 7. Browser URL/address bar vs Website search field
    @Test
    fun scenario07_browserDistinguishesUrlBarFromWebsiteSearchField() {
        val urlWindow = WindowContextSnapshot(
            packageName = "com.android.chrome",
            windowId = 50,
            focusedNodeIndex = 0,
            nodes = listOf(
                UiNodeSnapshot(
                    nodeIndex = 0,
                    viewIdResourceName = "com.android.chrome:id/url_bar",
                    hintText = "Search or type web address",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
                    isEditable = true,
                    isFocused = true
                )
            )
        )
        val webSearchWindow = WindowContextSnapshot(
            packageName = "com.android.chrome",
            windowId = 51,
            focusedNodeIndex = 0,
            nodes = listOf(
                UiNodeSnapshot(
                    nodeIndex = 0,
                    className = "android.webkit.WebView",
                    hintText = "Search Wikipedia",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
                    isEditable = true,
                    isFocused = true
                )
            )
        )
        val webSearchIme = ImeFieldMetadata(
            packageName = "com.android.chrome",
            inputType = InputType.TYPE_CLASS_TEXT,
            imeOptions = EditorInfo.IME_ACTION_SEARCH,
            hintText = "Search Wikipedia"
        )

        val urlRes = InputContextExtractor.extractContext(urlWindow, null)
        val searchRes = InputContextExtractor.extractContext(webSearchWindow, webSearchIme)

        assertEquals(FieldClassification.URL, urlRes.fieldType)
        assertEquals(RecipientType.UNKNOWN, urlRes.recipientContext.recipientType)

        assertEquals(FieldClassification.WEBSITE_SEARCH, searchRes.fieldType)
        assertEquals(RecipientType.UNKNOWN, searchRes.recipientContext.recipientType)
    }

    // 8. Custom Compose / non-EditText wrapper using labeledBy, parent, sibling labels
    @Test
    fun scenario08_customWrapperUsesLabeledByAndSiblingLabels() {
        val window = WindowContextSnapshot(
            packageName = "com.custom.forumapp",
            windowId = 60,
            focusedNodeIndex = 2,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, className = "android.view.ViewGroup"),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.view.View",
                    text = "Add a comment",
                    isEditable = false
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    className = "androidx.compose.ui.platform.ComposeView",
                    labeledByText = "Add a comment",
                    isEditable = true,
                    isFocused = true
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(FieldClassification.COMMENT_INPUT, result.fieldType)
        assertEquals("Add a comment", result.fieldLabel)
        assertEquals(FieldIdentityStatus.VERIFIED, result.identityStatus)
    }

    // 9. Accessibility unavailable fallback to IME EditorInfo
    @Test
    fun scenario09_accessibilityUnavailableFallsBackToImeEditorInfo() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        val editor = EditorInfo().apply {
            packageName = "org.mozilla.firefox"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            hintText = "Search on DuckDuckGo"
        }

        InputHistoryRecordingEngine.onStartInput(context, editor)
        val ctx = InputHistoryRecordingEngine.currentFieldContext
        assertNotNull(ctx)
        assertEquals(FieldClassification.WEBSITE_SEARCH, ctx!!.fieldType)
        assertEquals(ContextDetectionSource.IME, ctx.detectionSource)
        assertEquals(FieldIdentityStatus.VERIFIED, ctx.identityStatus)
        assertEquals(RecipientType.UNKNOWN, InputHistoryRecordingEngine.currentRecipientContext.recipientType)
    }

    // 10. Coordinated Accessibility + IME enrichment produces COMBINED source
    @Test
    fun scenario10_coordinatedAccessibilityAndImeProducesCombinedSource() {
        val recipient = RecipientContext(
            recipientType = RecipientType.DISPLAY_NAME,
            displayName = "Clara",
            confidence = RecipientConfidence.VERIFIED,
            source = RecipientSource.EXPLICIT_RECIPIENT_NODE,
            lastVerifiedAt = 5000L
        )
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "wa_composer",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldHint = "Message",
            fieldLabel = "Message",
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            fieldConfidence = 0.88f,
            viewIdName = "com.whatsapp:id/entry",
            inputType = InputType.TYPE_CLASS_TEXT,
            recipientContext = recipient,
            windowId = 70
        )

        val editor = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            hintText = "Message"
        }
        InputHistoryRecordingEngine.onStartInput(
            context = context,
            attribute = editor,
            isCoordinatedAccessibility = true
        )

        val ctx = InputHistoryRecordingEngine.currentFieldContext
        assertNotNull(ctx)
        assertEquals(FieldClassification.MESSAGE_COMPOSER, ctx!!.fieldType)
        assertEquals(ContextDetectionSource.COMBINED, ctx.detectionSource)
        assertEquals(FieldIdentityStatus.VERIFIED, ctx.identityStatus)
        assertEquals("Clara", InputHistoryRecordingEngine.currentRecipientContext.displayName)
    }

    // 11. Scrollable message history bubbles & composer text are never mistaken for recipient
    @Test
    fun scenario11_scrollableMessageBubblesAndComposerTextAreIgnored() {
        val window = WindowContextSnapshot(
            packageName = "com.whatsapp",
            windowId = 80,
            windowHeightPx = 2000,
            focusedNodeIndex = 4,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2000),
                // Top chrome app title only (should be filtered as noise!)
                UiNodeSnapshot(nodeIndex = 1, parentIndex = 0, depth = 1, text = "WhatsApp", topPx = 40, bottomPx = 90),
                // Message bubble inside RecyclerView at top of viewport
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isInsideScrollableList = true,
                    topPx = 100,
                    bottomPx = 1700
                ),
                UiNodeSnapshot(
                    nodeIndex = 3,
                    parentIndex = 2,
                    depth = 2,
                    className = "android.widget.TextView",
                    text = "Fake Sender In Bubble",
                    isInsideScrollableList = true,
                    topPx = 120,
                    bottomPx = 170
                ),
                UiNodeSnapshot(
                    nodeIndex = 4,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.EditText",
                    viewIdResourceName = "com.whatsapp:id/entry",
                    text = "Hi FakePerson",
                    hintText = "Message",
                    isEditable = true,
                    isFocused = true,
                    topPx = 1820,
                    bottomPx = 1950
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(FieldClassification.MESSAGE_COMPOSER, result.fieldType)
        assertEquals(RecipientType.UNKNOWN, result.recipientContext.recipientType)
        assertNull(result.recipientContext.displayName)
    }

    // 12. App-name, status, timestamp, and toolbar button noise filtered out
    @Test
    fun scenario12_statusTimestampsAndButtonChromeFilteredOut() {
        val window = WindowContextSnapshot(
            packageName = "org.thoughtcrime.securesms",
            windowId = 90,
            windowHeightPx = 2000,
            focusedNodeIndex = 5,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2000),
                UiNodeSnapshot(nodeIndex = 1, parentIndex = 0, depth = 1, className = "android.widget.ImageButton", contentDescription = "Navigate up", topPx = 40, bottomPx = 100),
                UiNodeSnapshot(nodeIndex = 2, parentIndex = 0, depth = 1, className = "android.widget.TextView", text = "online", topPx = 90, bottomPx = 120),
                UiNodeSnapshot(nodeIndex = 3, parentIndex = 0, depth = 1, className = "android.widget.TextView", text = "10:30 AM", topPx = 90, bottomPx = 120),
                UiNodeSnapshot(nodeIndex = 4, parentIndex = 0, depth = 1, className = "android.widget.ImageButton", contentDescription = "Video call", topPx = 40, bottomPx = 100),
                UiNodeSnapshot(
                    nodeIndex = 5,
                    parentIndex = 0,
                    depth = 1,
                    className = "android.widget.EditText",
                    hintText = "Signal message",
                    isEditable = true,
                    isFocused = true,
                    topPx = 1820,
                    bottomPx = 1950
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(RecipientType.UNKNOWN, result.recipientContext.recipientType)
    }

    // 13. Multiple email recipients / chips yield MULTIPLE_RECIPIENTS
    @Test
    fun scenario13_multipleEmailRecipientChipsExtractedCleanly() {
        val window = WindowContextSnapshot(
            packageName = "com.google.android.gm",
            windowId = 100,
            windowHeightPx = 2200,
            focusedNodeIndex = 3,
            nodes = listOf(
                UiNodeSnapshot(nodeIndex = 0, parentIndex = -1, depth = 0, topPx = 0, bottomPx = 2200),
                UiNodeSnapshot(
                    nodeIndex = 1,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/to_content",
                    text = "alice@example.com, bob@example.com",
                    topPx = 180,
                    bottomPx = 250
                ),
                UiNodeSnapshot(
                    nodeIndex = 2,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/subject",
                    hintText = "Subject",
                    topPx = 300,
                    bottomPx = 360
                ),
                UiNodeSnapshot(
                    nodeIndex = 3,
                    parentIndex = 0,
                    depth = 1,
                    viewIdResourceName = "com.google.android.gm:id/body",
                    hintText = "Compose email",
                    isEditable = true,
                    isFocused = true,
                    isMultiLine = true,
                    topPx = 400,
                    bottomPx = 1200
                )
            )
        )

        val result = InputContextExtractor.extractContext(window, null)
        assertEquals(FieldClassification.EMAIL_BODY, result.fieldType)
        assertEquals(RecipientType.MULTIPLE_RECIPIENTS, result.recipientContext.recipientType)
        val summary = result.recipientContext.rawRecipientSummary ?: ""
        assertTrue(summary.contains("alice@example.com"))
        assertTrue(summary.contains("bob@example.com"))
    }

    // 14. Stale context invalidation on window switch without editable focus
    @Test
    fun scenario14_staleContextInvalidatedOnWindowChangeWithoutFocus() {
        val alice = RecipientContext(
            recipientType = RecipientType.DISPLAY_NAME,
            displayName = "Alice",
            confidence = RecipientConfidence.VERIFIED,
            source = RecipientSource.EXPLICIT_RECIPIENT_NODE,
            lastVerifiedAt = 1000L
        )
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "wa_entry",
            currentText = "Hey",
            selStart = 3,
            selEnd = 3,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.MESSAGE_COMPOSER,
            recipientContext = alice,
            windowId = 20
        )
        assertEquals("Alice", InputHistoryRecordingEngine.currentRecipientContext.displayName)

        InputHistoryRecordingEngine.onAccessibilityWindowChangedWithoutEditableFocus(
            context = context,
            packageName = "com.android.launcher"
        )
        assertEquals(RecipientType.UNKNOWN, InputHistoryRecordingEngine.currentRecipientContext.recipientType)
        assertEquals(1, closedSessions.size)
        assertEquals("Alice", closedSessions[0].recipient_display_name)
    }

    // 15. Privacy exclusions (password, OTP, incognito, excluded package) produce NO recipient and NO capture
    @Test
    fun scenario15_privacyExclusionsBlockCaptureAndRecipientContext() {
        val secretRecipient = RecipientContext(
            recipientType = RecipientType.USERNAME,
            username = "@sensitive_user",
            confidence = RecipientConfidence.VERIFIED,
            source = RecipientSource.EXPLICIT_RECIPIENT_NODE
        )

        // Password field
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.whatsapp",
            fieldKey = "pwd_field",
            currentText = "Secret123",
            selStart = 9,
            selEnd = 9,
            isPassword = true,
            isSensitive = false,
            recipientContext = secretRecipient,
            windowId = 30
        )
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)
        assertEquals(RecipientType.UNKNOWN, InputHistoryRecordingEngine.currentRecipientContext.recipientType)

        // Incognito IME
        val incognitoEditor = EditorInfo().apply {
            packageName = "com.android.chrome"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        InputHistoryRecordingEngine.onStartInput(context, incognitoEditor)
        assertTrue(InputHistoryRecordingEngine.isIncognitoImeActive)
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)

        // Excluded package
        InputHistoryRecordingEngine.testBlockedPackages = setOf("com.bank.app")
        InputHistoryRecordingEngine.updateImeContextForAccessibility(context, null)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.bank.app",
            fieldKey = "pin_box",
            currentText = "1234",
            selStart = 4,
            selEnd = 4,
            isPassword = false,
            isSensitive = false,
            recipientContext = secretRecipient,
            windowId = 31
        )
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)
        assertEquals(RecipientType.UNKNOWN, InputHistoryRecordingEngine.currentRecipientContext.recipientType)
    }

    // 16. Diagnostic logs never contain private typed text, usernames, emails, or display names
    @Test
    fun scenario16_diagnosticLogsNeverContainPiiOrTypedText() {
        val sensitiveDisplayName = "SecretPersonXYZ"
        val sensitiveEmail = "private.alice.99@secretmail.org"
        val sensitiveTypedText = "ConfidentialMessageBody42"

        val recipient = RecipientContext(
            recipientType = RecipientType.EMAIL_ADDRESS,
            displayName = sensitiveDisplayName,
            email = sensitiveEmail,
            confidence = RecipientConfidence.VERIFIED,
            source = RecipientSource.RECIPIENT_FIELD_VALUE,
            lastVerifiedAt = 9000L
        )
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = "com.google.android.gm",
            fieldKey = "gm_body",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.EMAIL_BODY,
            recipientContext = recipient,
            windowId = 40
        )
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = "com.google.android.gm",
            fieldKey = "gm_body",
            newText = sensitiveTypedText,
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = sensitiveTypedText.length,
            selStart = sensitiveTypedText.length,
            selEnd = sensitiveTypedText.length,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.EMAIL_BODY,
            recipientContext = recipient,
            windowId = 40
        )
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        val diagText = CaptureDiagnostics.snapshot().joinToString("\n") {
            "${it.eventType} ${it.contextTransition} ${it.detail}"
        }
        val appLogs = AppLogManager.getFormattedLogs()

        assertFalse("Diagnostic events must never contain recipient display name", diagText.contains(sensitiveDisplayName))
        assertFalse("Diagnostic events must never contain recipient email", diagText.contains(sensitiveEmail))
        assertFalse("Diagnostic events must never contain typed body text", diagText.contains(sensitiveTypedText))
        assertFalse("AppLogManager must never contain recipient display name", appLogs.contains(sensitiveDisplayName))
        assertFalse("AppLogManager must never contain recipient email", appLogs.contains(sensitiveEmail))
        assertFalse("AppLogManager must never contain typed body text", appLogs.contains(sensitiveTypedText))
    }

    // 17. Real SQLite MIGRATION_8_9 upgrade + Room persistence + InputContextDisplayHelper formatting
    @Test
    fun scenario17_roomMigration8To9PersistenceAndDisplayHelper() {
        val dbName = "test_migration_8_9_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create authentic v8 schema table and insert a pre-upgrade row
        val openHelperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `input_history` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `app_package` TEXT NOT NULL,
                            `app_label` TEXT NOT NULL,
                            `start_timestamp` INTEGER NOT NULL,
                            `end_timestamp` INTEGER NOT NULL,
                            `status` TEXT NOT NULL,
                            `final_text` TEXT NOT NULL,
                            `initial_text` TEXT NOT NULL DEFAULT '',
                            `user_id` INTEGER,
                            `attribution_confidence` REAL NOT NULL DEFAULT 1.0,
                            `attribution_evidence` TEXT,
                            `field_fingerprint` TEXT NOT NULL DEFAULT 'legacy',
                            `record_kind` TEXT NOT NULL DEFAULT 'LEGACY',
                            `checkpoint_updated_at` INTEGER,
                            `lifecycle_id` TEXT NOT NULL DEFAULT 'legacy',
                            `retry_of` INTEGER,
                            `duplicate_group_id` TEXT,
                            `effective_user_id` INTEGER,
                            `effective_package_name` TEXT,
                            `corrected_at` INTEGER,
                            `is_password_entry` INTEGER NOT NULL DEFAULT 0,
                            `vault_entry_id` TEXT
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `deletion_events` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `session_id` INTEGER NOT NULL,
                            `char_or_word` TEXT NOT NULL,
                            `position` INTEGER NOT NULL,
                            `deleted_at` INTEGER NOT NULL,
                            FOREIGN KEY(`session_id`) REFERENCES `input_history`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                        )
                        """.trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_deletion_events_session_id` ON `deletion_events` (`session_id`)")
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `attribution_corrections` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `record_id` INTEGER NOT NULL,
                            `old_user_id` INTEGER,
                            `old_package_name` TEXT NOT NULL,
                            `new_user_id` INTEGER,
                            `new_package_name` TEXT NOT NULL,
                            `evidence` TEXT NOT NULL,
                            `created_at` INTEGER NOT NULL,
                            FOREIGN KEY(`record_id`) REFERENCES `input_history`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                        )
                        """.trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_attribution_corrections_record_id` ON `attribution_corrections` (`record_id`)")
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `chat_message_drafts` (
                            `event_id` TEXT NOT NULL,
                            `session_id` TEXT NOT NULL,
                            `sequence_number` INTEGER NOT NULL,
                            `created_at_millis` INTEGER NOT NULL,
                            `updated_at_millis` INTEGER NOT NULL,
                            `target_package_name` TEXT NOT NULL,
                            `field_type` TEXT NOT NULL,
                            `is_password_entry` INTEGER NOT NULL DEFAULT 0,
                            `message_status` TEXT NOT NULL,
                            `recipient_token` TEXT,
                            `recipient_source` TEXT NOT NULL,
                            `recipient_confidence` TEXT NOT NULL,
                            `masked_preview` TEXT NOT NULL DEFAULT '••••••••',
                            `encrypted_content_ref` TEXT NOT NULL,
                            `deleted_at_millis` INTEGER,
                            PRIMARY KEY(`event_id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_session_id` ON `chat_message_drafts` (`session_id`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_created_at` ON `chat_message_drafts` (`created_at_millis`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_package` ON `chat_message_drafts` (`target_package_name`)")
                    db.execSQL(
                        """
                        INSERT INTO `input_history` (`id`, `app_package`, `app_label`, `start_timestamp`, `end_timestamp`, `status`, `final_text`)
                        VALUES (1, 'com.whatsapp', 'WhatsApp', 1000, 2000, 'SENT', 'Legacy row text')
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(openHelperConfig).use { helper ->
            helper.writableDatabase.use { /* creates & seeds v8 DB */ }
        }

        val migratedDb = Room.databaseBuilder(context, InputHistoryDatabase::class.java, dbName)
            .addMigrations(InputHistoryDatabase.MIGRATION_8_9, InputHistoryDatabase.MIGRATION_9_10)
            .allowMainThreadQueries()
            .build()
        try {
            val allAfterUpgrade = migratedDb.inputHistoryDao().getAllSessionsList()
            assertEquals(1, allAfterUpgrade.size)
            val legacyRow = allAfterUpgrade[0]
            assertEquals("Legacy row text", legacyRow.final_text)
            assertEquals("UNKNOWN", legacyRow.field_type)
            assertEquals("UNKNOWN", legacyRow.recipient_type)

            val enriched = InputHistorySession(
                id = 2L,
                app_package = "com.whatsapp",
                app_label = "WhatsApp",
                start_timestamp = 3000L,
                end_timestamp = 4000L,
                status = "SENT",
                final_text = "On my way!",
                field_type = FieldClassification.MESSAGE_COMPOSER.name,
                field_label = "Message",
                field_hint = "Message",
                field_resource_id = "com.whatsapp:id/entry",
                field_confidence = 0.94f,
                field_identity_status = FieldIdentityStatus.VERIFIED.name,
                field_detection_source = ContextDetectionSource.COMBINED.name,
                recipient_type = RecipientType.DISPLAY_NAME.name,
                recipient_display_name = "Alice",
                recipient_username = null,
                recipient_email = null,
                recipient_confidence = RecipientConfidence.VERIFIED.name,
                recipient_source = RecipientSource.EXPLICIT_RECIPIENT_NODE.name,
                context_last_verified_at = 4000L
            )
            migratedDb.inputHistoryDao().insertSession(enriched)

            val loaded = migratedDb.inputHistoryDao().getSessionById(2L)
            assertNotNull(loaded)
            assertEquals("MESSAGE_COMPOSER", loaded!!.field_type)
            assertEquals("Alice", loaded.recipient_display_name)
            assertEquals("VERIFIED", loaded.field_identity_status)

            val displayText = InputContextDisplayHelper.formatSessionContext(context, loaded)
            assertEquals("Message composer · To: Alice", displayText)
            assertNull(InputContextDisplayHelper.formatSessionContext(context, loaded.copy(is_password_entry = true)))
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    // 18. Backup export/import round-trip preserves new columns & handles legacy pre-v9 backup JSON safely
    @Test
    fun scenario18_backupRoundTripAndPreV9BackwardCompatibility() {
        val db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        // Inject our in-memory DB instance temporarily via reflection for HistoryBackupManager
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        val prevDb = dbField.get(null)
        dbField.set(null, db)
        try {
            val session = InputHistorySession(
                id = 10L,
                app_package = "org.telegram.messenger",
                app_label = "Telegram",
                start_timestamp = 1000L,
                end_timestamp = 2000L,
                status = "SENT",
                final_text = "Ping me back",
                field_type = FieldClassification.MESSAGE_COMPOSER.name,
                field_label = "Message",
                field_confidence = 0.91f,
                field_identity_status = FieldIdentityStatus.VERIFIED.name,
                field_detection_source = ContextDetectionSource.ACCESSIBILITY.name,
                recipient_type = RecipientType.USERNAME.name,
                recipient_display_name = "David",
                recipient_username = "@david_dev",
                recipient_confidence = RecipientConfidence.HIGH.name,
                recipient_source = RecipientSource.HEADER_TITLE.name,
                context_last_verified_at = 2000L
            )
            db.inputHistoryDao().insertSession(session)

            val out = ByteArrayOutputStream()
            val exportedCount = HistoryBackupManager.exportEncryptedHistory(context, out, "StrongPass#2026")
            assertEquals(1, exportedCount)

            db.inputHistoryDao().deleteById(session.id)
            assertTrue(db.inputHistoryDao().getAllSessionsList().isEmpty())

            val importRes = HistoryBackupManager.importEncryptedHistory(
                context,
                ByteArrayInputStream(out.toByteArray()),
                "StrongPass#2026"
            )
            assertTrue(importRes is HistoryBackupManager.ImportResult.Success)
            val restored = db.inputHistoryDao().getSessionById(10L)
            assertNotNull(restored)
            assertEquals("MESSAGE_COMPOSER", restored!!.field_type)
            assertEquals("@david_dev", restored.recipient_username)
            assertEquals("David", restored.recipient_display_name)

            // Now synthesize a legacy pre-v9 backup JSON lacking all 14 new columns
            val legacyPayloadJson = """
                {
                  "schema_version": 1,
                  "exported_at": 1700000000000,
                  "sessions": [
                    {
                      "session": {
                        "id": 99,
                        "app_package": "com.notes",
                        "app_label": "Notes",
                        "start_timestamp": 500,
                        "end_timestamp": 900,
                        "status": "SENT",
                        "final_text": "Old backup entry"
                      },
                      "deletions": []
                    }
                  ]
                }
            """.trimIndent()
            val encryptedLegacy = encryptLegacyPayloadForTest(legacyPayloadJson, "StrongPass#2026")
            val legacyRes = HistoryBackupManager.importEncryptedHistory(
                context,
                ByteArrayInputStream(encryptedLegacy),
                "StrongPass#2026"
            )
            assertTrue("Legacy backup without v9 columns must import cleanly", legacyRes is HistoryBackupManager.ImportResult.Success)
            val legacyImported = db.inputHistoryDao().getSessionById(99L)
            assertNotNull(legacyImported)
            assertEquals("UNKNOWN", legacyImported!!.field_type)
            assertEquals("UNAVAILABLE", legacyImported.field_identity_status)
            assertEquals("UNKNOWN", legacyImported.recipient_type)
            assertEquals("NONE", legacyImported.recipient_source)
        } finally {
            dbField.set(null, prevDb)
            db.close()
        }
    }

    private fun encryptLegacyPayloadForTest(payloadJson: String, password: String): ByteArray {
        val salt = ByteArray(16) { 0x11 }
        val iv = ByteArray(12) { 0x22 }
        val keySpec = PBEKeySpec(password.toCharArray(), salt, 100000, 256)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(keySpec).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(payloadJson.toByteArray(Charsets.UTF_8))

        val container = mapOf(
            "format" to HistoryBackupManager.BACKUP_FORMAT,
            "version" to 1,
            "kdf" to HistoryBackupManager.KDF_ALGORITHM,
            "iterations" to 100000,
            "salt" to android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP),
            "iv" to android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP),
            "ciphertext" to android.util.Base64.encodeToString(ciphertext, android.util.Base64.NO_WRAP)
        )
        return Gson().toJson(container).toByteArray(Charsets.UTF_8)
    }
}
