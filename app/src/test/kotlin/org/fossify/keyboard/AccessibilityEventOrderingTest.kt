package org.fossify.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine.PendingEditOwner
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine.PendingImeEdit
import org.fossify.keyboard.services.InputHistoryAccessibilityService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic tests for Accessibility event ordering, source/root window consistency,
 * monotonic transition generations, immutable PendingEditOwner isolation, and stale-event
 * rejection during rapid A <-> B transitions.
 *
 * Uses synthetic test packages, an injectable fake monotonic clock, and CountDownLatch
 * barriers (zero arbitrary sleeps).
 */
@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class AccessibilityEventOrderingTest {

    private companion object {
        const val APP_A = "org.fossify.keyboard.testapp.alpha"
        const val APP_B = "org.fossify.keyboard.testapp.beta"
        const val OWN_IME = "org.fossify.keyboard"
        const val SYSTEM_UI = "com.android.systemui"
    }

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase
    private var prevDb: Any? = null
    private val fakeClockMs = AtomicLong(10_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        setDatabaseInstance(db)

        CaptureDiagnostics.init(context)
        CaptureDiagnostics.clear(clearDisk = true)

        fakeClockMs.set(10_000L)
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 0L
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 5_000L
        InputHistoryRecordingEngine.monotonicEventClockMs = { fakeClockMs.get() }
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        Config.newInstance(context).apply {
            recordInputHistory = true
            blockedHistoryPackages = mutableSetOf()
        }
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.flushPendingDbWrites(5000L)
        InputHistoryRecordingEngine.resetForTests()
        setDatabaseInstance(prevDb)
        db.close()
        CaptureDiagnostics.clear(clearDisk = true)
    }

    private fun setDatabaseInstance(instance: Any?) {
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        if (prevDb == null && instance === db) {
            prevDb = dbField.get(null)
        }
        dbField.set(null, instance)
    }

    private fun editor(pkg: String, fieldId: Int): EditorInfo = EditorInfo().apply {
        this.packageName = pkg
        this.fieldId = fieldId
        this.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        this.imeOptions = EditorInfo.IME_ACTION_SEND
    }

    private fun assertNoRawTextInDiagnostics(vararg forbidden: String) {
        val report = CaptureDiagnostics.formatReport()
        for (token in forbidden) {
            assertFalse("Diagnostics must never contain raw typed text '$token'", report.contains(token))
        }
    }

    // --- Pure Accessibility guard unit tests ---

    @Test
    fun evaluateSourceAndRootConsistency_enforcesWindowAndPackageMatch() {
        assertTrue(
            InputHistoryAccessibilityService.evaluateSourceAndRootConsistency(
                eventPkg = APP_A,
                sourcePkg = APP_A,
                sourceWindowId = 10,
                rootPkg = APP_A,
                rootWindowId = 10,
                ownPackageName = OWN_IME
            ).accepted
        )

        val winMismatch = InputHistoryAccessibilityService.evaluateSourceAndRootConsistency(
            eventPkg = APP_A,
            sourcePkg = APP_A,
            sourceWindowId = 10,
            rootPkg = APP_A,
            rootWindowId = 20,
            ownPackageName = OWN_IME
        )
        assertFalse(winMismatch.accepted)
        assertEquals("source_root_window_mismatch", winMismatch.reason)

        val srcPkgMismatch = InputHistoryAccessibilityService.evaluateSourceAndRootConsistency(
            eventPkg = APP_B,
            sourcePkg = APP_A,
            sourceWindowId = 10,
            rootPkg = APP_B,
            rootWindowId = 10,
            ownPackageName = OWN_IME
        )
        assertFalse(srcPkgMismatch.accepted)
        assertEquals("source_root_package_mismatch", srcPkgMismatch.reason)

        val eventPkgMismatch = InputHistoryAccessibilityService.evaluateSourceAndRootConsistency(
            eventPkg = APP_A,
            sourcePkg = APP_B,
            sourceWindowId = 10,
            rootPkg = APP_B,
            rootWindowId = 10,
            ownPackageName = OWN_IME
        )
        assertFalse(eventPkgMismatch.accepted)
        assertEquals("event_root_package_mismatch", eventPkgMismatch.reason)

        // Transient system root (e.g., SystemUI shade) does not falsely reject matching app event
        assertTrue(
            InputHistoryAccessibilityService.evaluateSourceAndRootConsistency(
                eventPkg = APP_A,
                sourcePkg = APP_A,
                sourceWindowId = 10,
                rootPkg = SYSTEM_UI,
                rootWindowId = -1,
                ownPackageName = OWN_IME
            ).accepted
        )
    }

    @Test
    fun evaluateFocusEventStaleness_rejectsOutOfOrderMismatchedAndStaleEditableFocus() {
        val outOfOrder = InputHistoryAccessibilityService.evaluateFocusEventStaleness(
            nodePkg = APP_A,
            sourceWindowId = 10,
            rootPkg = APP_A,
            rootWindowId = 10,
            ownPackageName = OWN_IME,
            eventTimeMs = 900L,
            lastAcceptedFocusEventTimeMs = 1000L,
            recentImePkg = APP_A,
            activeEnginePkg = APP_A
        )
        assertFalse(outOfOrder.accepted)
        assertEquals("out_of_order_focus_event", outOfOrder.reason)

        val winMismatch = InputHistoryAccessibilityService.evaluateFocusEventStaleness(
            nodePkg = APP_A,
            sourceWindowId = 10,
            rootPkg = APP_B,
            rootWindowId = 20,
            ownPackageName = OWN_IME,
            eventTimeMs = 1100L,
            lastAcceptedFocusEventTimeMs = 1000L,
            recentImePkg = APP_B,
            activeEnginePkg = APP_B
        )
        assertFalse(winMismatch.accepted)
        assertEquals("focus_source_root_window_mismatch", winMismatch.reason)

        val staleEditableForRoot = InputHistoryAccessibilityService.evaluateFocusEventStaleness(
            nodePkg = APP_A,
            sourceWindowId = -1,
            rootPkg = APP_B,
            rootWindowId = 20,
            ownPackageName = OWN_IME,
            eventTimeMs = 1100L,
            lastAcceptedFocusEventTimeMs = 1000L,
            recentImePkg = APP_B,
            activeEnginePkg = APP_B
        )
        assertFalse(staleEditableForRoot.accepted)
        assertEquals("focus_stale_for_current_root", staleEditableForRoot.reason)

        val staleForActiveIme = InputHistoryAccessibilityService.evaluateFocusEventStaleness(
            nodePkg = APP_A,
            sourceWindowId = 10,
            rootPkg = "",
            rootWindowId = -1,
            ownPackageName = OWN_IME,
            eventTimeMs = 1100L,
            lastAcceptedFocusEventTimeMs = 1000L,
            recentImePkg = APP_B,
            activeEnginePkg = APP_B
        )
        assertFalse(staleForActiveIme.accepted)
        assertEquals("focus_stale_for_active_ime", staleForActiveIme.reason)

        // Genuine switch where root confirms the new package is allowed
        val genuineSwitch = InputHistoryAccessibilityService.evaluateFocusEventStaleness(
            nodePkg = APP_B,
            sourceWindowId = 20,
            rootPkg = APP_B,
            rootWindowId = 20,
            ownPackageName = OWN_IME,
            eventTimeMs = 1200L,
            lastAcceptedFocusEventTimeMs = 1000L,
            recentImePkg = APP_A,
            activeEnginePkg = APP_A
        )
        assertTrue(genuineSwitch.accepted)
    }

    // --- Engine stale-event & session boundary tests ---

    @Test
    fun staleTextEventFromAppA_arrivingAfterSwitchToB_isRejectedWithoutContaminatingB() {
        fakeClockMs.set(1_000L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = APP_A,
            fieldKey = "field_a",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 10,
            eventTimeMs = 1_000L,
            rootWindowId = 10
        )
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        fakeClockMs.set(1_050L)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = APP_A,
            fieldKey = "field_a",
            newText = "A1 A2 A3 A4 A5",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 14,
            selStart = 14,
            selEnd = 14,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 10,
            eventTimeMs = 1_050L,
            rootWindowId = 10
        )

        // Switch immediately to B at t = 1_100ms
        fakeClockMs.set(1_100L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = APP_B,
            fieldKey = "field_b",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 20,
            eventTimeMs = 1_100L,
            rootWindowId = 20
        )
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        fakeClockMs.set(1_150L)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = APP_B,
            fieldKey = "field_b",
            newText = "B1 B2 B3 B4 B5",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 14,
            selStart = 14,
            selEnd = 14,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 20,
            eventTimeMs = 1_150L,
            rootWindowId = 20
        )

        // Delayed event from A (generated at t=1_080ms before switch to B) arrives late
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = APP_A,
            fieldKey = "field_a",
            newText = "A1 A2 A3 A4 A5 STALE",
            beforeTextHint = "A1 A2 A3 A4 A5",
            fromIndexHint = 14,
            removedCountHint = 0,
            addedCountHint = 6,
            selStart = 20,
            selEnd = 20,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 10,
            eventTimeMs = 1_080L,
            rootWindowId = 10
        )

        assertEquals(APP_B, InputHistoryRecordingEngine.currentPackage)
        assertEquals(lifeB, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("B1 B2 B3 B4 B5", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals("A1 A2 A3 A4 A5", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("B1 B2 B3 B4 B5", rows.first { it.lifecycle_id == lifeB }.final_text)

        val staleEvents = CaptureDiagnostics.snapshot().filter {
            it.decisionReason == ReasonCode.SESSION_ID_MISMATCH && it.detail.contains("stale=true")
        }
        assertTrue("Expected stale rejection diagnostic", staleEvents.isNotEmpty())
        assertTrue(staleEvents.any { it.eventType == "text_changed_rejected_stale" })
        assertNoRawTextInDiagnostics("A1", "A5", "STALE", "B1", "B5")
    }

    @Test
    fun staleFocusEventFromAppA_afterSwitchToB_doesNotReactivateOldSession() {
        fakeClockMs.set(2_000L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "alpha_msg",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 2_000L, rootWindowId = 10
        )
        val genA = InputHistoryRecordingEngine.currentTransitionGeneration

        fakeClockMs.set(2_100L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_B, fieldKey = "fb", currentText = "beta_msg",
            selStart = 8, selEnd = 8, isPassword = false, isSensitive = false,
            windowId = 20, eventTimeMs = 2_100L, rootWindowId = 20
        )
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId

        // 1) Delayed focus with older eventTimeMs
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "alpha_msg",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 2_050L, rootWindowId = 10
        )
        // 2) Delayed focus with obsolete transition generation (even if eventTimeMs is newer)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "alpha_msg",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 2_200L, rootWindowId = 10,
            expectedTransitionGeneration = genA
        )
        // 3) Delayed focus with mismatched source/root window IDs
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "alpha_msg",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 2_300L, rootWindowId = 20
        )
        // 4) Delayed window-without-focus event from A
        InputHistoryRecordingEngine.onAccessibilityWindowChangedWithoutEditableFocus(
            context = context, packageName = APP_A, eventTimeMs = 2_060L, rootWindowId = 10
        )

        assertEquals(APP_B, InputHistoryRecordingEngine.currentPackage)
        assertEquals(lifeB, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("beta_msg", InputHistoryRecordingEngine.getLiveShadowText())

        val rejected = CaptureDiagnostics.snapshot().filter {
            it.decisionReason == ReasonCode.SESSION_ID_MISMATCH && it.detail.contains("stale=true")
        }
        assertEquals(4, rejected.size)
        assertNoRawTextInDiagnostics("alpha_msg", "beta_msg")
    }

    @Test
    fun switchBackToAppA_whileOlderBEventIsPending_preservesNewASession() {
        fakeClockMs.set(3_000L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "A_first",
            selStart = 7, selEnd = 7, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 3_000L, rootWindowId = 10
        )
        val lifeA1 = InputHistoryRecordingEngine.currentLifecycleId

        fakeClockMs.set(3_100L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_B, fieldKey = "fb", currentText = "B_only",
            selStart = 6, selEnd = 6, isPassword = false, isSensitive = false,
            windowId = 20, eventTimeMs = 3_100L, rootWindowId = 20
        )
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId

        fakeClockMs.set(3_200L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "",
            selStart = 0, selEnd = 0, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 3_200L, rootWindowId = 10
        )
        val lifeA2 = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals(lifeA1, lifeA2)

        fakeClockMs.set(3_250L)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context, packageName = APP_A, fieldKey = "fa", newText = "A_second",
            beforeTextHint = "", fromIndexHint = 0, removedCountHint = 0, addedCountHint = 8,
            selStart = 8, selEnd = 8, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 3_250L, rootWindowId = 10
        )

        // Late B text event from before returning to A arrives now
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context, packageName = APP_B, fieldKey = "fb", newText = "B_only_late",
            beforeTextHint = "B_only", fromIndexHint = 6, removedCountHint = 0, addedCountHint = 5,
            selStart = 11, selEnd = 11, isPassword = false, isSensitive = false,
            windowId = 20, eventTimeMs = 3_150L, rootWindowId = 20
        )

        assertEquals(lifeA2, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("A_second", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(3, rows.size)
        assertEquals("A_first", rows.first { it.lifecycle_id == lifeA1 }.final_text)
        assertEquals("B_only", rows.first { it.lifecycle_id == lifeB }.final_text)
        assertEquals("A_second", rows.first { it.lifecycle_id == lifeA2 }.final_text)
    }

    @Test
    fun windowIdReuse_10_to_11_to_10_acceptsNewGenerationAndRejectsOldEvent() {
        fakeClockMs.set(4_000L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa", currentText = "win10_old",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 4_000L, rootWindowId = 10
        )
        val gen1 = InputHistoryRecordingEngine.currentTransitionGeneration

        fakeClockMs.set(4_100L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_B, fieldKey = "fb", currentText = "win11_mid",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 11, eventTimeMs = 4_100L, rootWindowId = 11
        )

        // Window ID 10 is reused by Android for a brand new transition at t=4_200ms
        fakeClockMs.set(4_200L)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "fa2", currentText = "win10_new",
            selStart = 9, selEnd = 9, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 4_200L, rootWindowId = 10
        )
        val lifeNew = InputHistoryRecordingEngine.currentLifecycleId
        assertEquals("win10_new", InputHistoryRecordingEngine.getLiveShadowText())

        // Stale event carrying reused windowId 10 but old generation / old eventTime must be rejected
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context, packageName = APP_A, fieldKey = "fa", newText = "win10_old_stale",
            beforeTextHint = "win10_old", fromIndexHint = 9, removedCountHint = 0, addedCountHint = 6,
            selStart = 15, selEnd = 15, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 4_050L, rootWindowId = 10,
            expectedTransitionGeneration = gen1
        )
        assertEquals(lifeNew, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("win10_new", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun pendingImeFlushWithOldPackage_afterSwitchToB_isRejectedAndDoesNotCorruptB() {
        fakeClockMs.set(5_000L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 501))
        InputHistoryRecordingEngine.onKeystroke("alpha_text", context)

        fakeClockMs.set(5_100L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 502))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("beta_text", context)

        // Delayed onFinishInput / hide from A invokes flushPendingImeRecovery with expectedPackage = APP_A
        InputHistoryRecordingEngine.flushPendingImeRecovery(
            context = context,
            actualFieldText = "alpha_text",
            expectedPackage = APP_A
        )

        assertEquals(lifeB, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("beta_text", InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue(
            CaptureDiagnostics.snapshot().any {
                it.eventType == "ignored_stale_ime_flush" &&
                    it.decisionReason == ReasonCode.SESSION_ID_MISMATCH &&
                    it.detail.contains("stale=true")
            }
        )
    }

    @Test
    fun ownedPendingImeEdit_withMismatchedOwner_isDroppedWithoutMutatingActiveSession() {
        fakeClockMs.set(6_000L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 601))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("clean_beta", context)

        // Simulate a delayed edit owned by A lingering inside pendingSuppressedImeEdits
        val pendingField = InputHistoryRecordingEngine::class.java.getDeclaredField("pendingSuppressedImeEdits")
        pendingField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val list = pendingField.get(InputHistoryRecordingEngine) as MutableList<Any>
        val ownedClass = Class.forName(
            "org.fossify.keyboard.helpers.InputHistoryRecordingEngine\$OwnedPendingImeEdit"
        )
        val ownedCtor = ownedClass.getDeclaredConstructor(
            PendingImeEdit::class.java,
            PendingEditOwner::class.java
        ).apply { isAccessible = true }
        val staleOwnedEdit = ownedCtor.newInstance(
            PendingImeEdit.Insert("LEAK_FROM_A", 6_000L),
            PendingEditOwner(
                operationId = 999_001L,
                lifecycleId = "stale-life-a",
                sessionToken = 123L,
                fieldKey = "(null,$APP_A,stale_field)",
                packageName = APP_A,
                monotonicTimestampMs = 5_900L,
                transitionGeneration = 0L
            )
        )
        list.add(staleOwnedEdit)

        // Even with no expectedPackage supplied, owner mismatch must drop the orphaned edit
        InputHistoryRecordingEngine.flushPendingImeRecovery(context = context, actualFieldText = null)

        assertEquals(lifeB, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("clean_beta", InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue(list.isEmpty())
        assertTrue(
            CaptureDiagnostics.snapshot().any {
                it.eventType == "pending_ime_edit_owner_mismatch" &&
                    it.decisionReason == ReasonCode.SESSION_ID_MISMATCH &&
                    it.detail.contains("stale=true")
            }
        )
        assertNoRawTextInDiagnostics("LEAK_FROM_A", "clean_beta")
    }

    @Test
    fun outOfOrderDbWrites_andPendingDeletionsInA_stayIsolatedPerLifecycle() {
        val alphaWriteStarted = CountDownLatch(1)
        val allowAlphaWriteToFinish = CountDownLatch(1)
        val alphaBlockedOnce = AtomicBoolean(false)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "close_session" && alphaBlockedOnce.compareAndSet(false, true)) {
                alphaWriteStarted.countDown()
                assertTrue(allowAlphaWriteToFinish.await(5, TimeUnit.SECONDS))
            }
            block()
        }

        fakeClockMs.set(7_000L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 701))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("abcX", context)
        InputHistoryRecordingEngine.onBackspace(context) // deletes 'X'

        fakeClockMs.set(7_100L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 702))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("beta_ok", context)

        assertTrue(alphaWriteStarted.await(5, TimeUnit.SECONDS))

        // Close B while A's DB write is still blocked in flight
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        // Now deliver a stale Accessibility event from A while A's DB write finishes out of order
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context, packageName = APP_A, fieldKey = "701", newText = "abcX_stale",
            beforeTextHint = "abc", fromIndexHint = 3, removedCountHint = 0, addedCountHint = 7,
            selStart = 10, selEnd = 10, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 7_020L, rootWindowId = 10
        )

        allowAlphaWriteToFinish.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        val rowA = rows.first { it.lifecycle_id == lifeA }
        val rowB = rows.first { it.lifecycle_id == lifeB }
        assertEquals("abcX", rowA.final_text)
        assertEquals("beta_ok", rowB.final_text)

        val delA = db.deletionEventDao().getDeletionsForSession(rowA.id)
        val delB = db.deletionEventDao().getDeletionsForSession(rowB.id)
        assertEquals(listOf("X"), delA.map { it.char_or_word })
        assertTrue(delB.isEmpty())
    }

    @Test
    fun keyboardDismissalAndReopenDuringSwitch_preservesExactFinalText() {
        fakeClockMs.set(8_000L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 801))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("draft_a", context)
        InputHistoryRecordingEngine.flushPendingImeRecovery(context, actualFieldText = "draft_a", expectedPackage = APP_A)

        // Switch to B and reopen keyboard
        fakeClockMs.set(8_100L)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 802))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("draft_b", context)

        // Late A event after keyboard reopen in B must be rejected
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context, packageName = APP_A, fieldKey = "801", currentText = "draft_a",
            selStart = 7, selEnd = 7, isPassword = false, isSensitive = false,
            windowId = 10, eventTimeMs = 8_020L, rootWindowId = 10
        )

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals("draft_a", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("draft_b", rows.first { it.lifecycle_id == lifeB }.final_text)
    }

    @Test
    fun twentyAlternatingTransitionsWithInjectedStaleEvents_zeroDuplicatesZeroContamination() {
        val expected = mutableListOf<Triple<String, String, String>>()
        var t = 10_000L

        for (i in 0 until 20) {
            val prevEventTimeA = t
            t += 100L
            fakeClockMs.set(t)
            val textA = "ALPHA_MSG_$i"
            InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
                context = context, packageName = APP_A, fieldKey = "fa_$i", currentText = "",
                selStart = 0, selEnd = 0, isPassword = false, isSensitive = false,
                windowId = 10, eventTimeMs = t, rootWindowId = 10
            )
            val lifeA = InputHistoryRecordingEngine.currentLifecycleId
            InputHistoryRecordingEngine.onAccessibilityTextChanged(
                context = context, packageName = APP_A, fieldKey = "fa_$i", newText = textA,
                beforeTextHint = "", fromIndexHint = 0, removedCountHint = 0, addedCountHint = textA.length,
                selStart = textA.length, selEnd = textA.length, isPassword = false, isSensitive = false,
                windowId = 10, eventTimeMs = t + 10L, rootWindowId = 10
            )
            expected.add(Triple(lifeA, APP_A, textA))

            // Switch to B and inject a stale event from A
            val staleTimeA = t + 5L
            t += 100L
            fakeClockMs.set(t)
            val textB = "BETA_MSG_$i"
            InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
                context = context, packageName = APP_B, fieldKey = "fb_$i", currentText = "",
                selStart = 0, selEnd = 0, isPassword = false, isSensitive = false,
                windowId = 20, eventTimeMs = t, rootWindowId = 20
            )
            val lifeB = InputHistoryRecordingEngine.currentLifecycleId
            InputHistoryRecordingEngine.onAccessibilityTextChanged(
                context = context, packageName = APP_B, fieldKey = "fb_$i", newText = textB,
                beforeTextHint = "", fromIndexHint = 0, removedCountHint = 0, addedCountHint = textB.length,
                selStart = textB.length, selEnd = textB.length, isPassword = false, isSensitive = false,
                windowId = 20, eventTimeMs = t + 10L, rootWindowId = 20
            )
            // Inject stale event from A after B is already active
            InputHistoryRecordingEngine.onAccessibilityTextChanged(
                context = context, packageName = APP_A, fieldKey = "fa_$i", newText = "${textA}_CONTAM",
                beforeTextHint = textA, fromIndexHint = textA.length, removedCountHint = 0, addedCountHint = 7,
                selStart = textA.length + 7, selEnd = textA.length + 7, isPassword = false, isSensitive = false,
                windowId = 10, eventTimeMs = staleTimeA, rootWindowId = 10
            )
            // Also inject stale focus from previous cycle if available
            if (i > 0) {
                InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
                    context = context, packageName = APP_A, fieldKey = "fa_${i - 1}", currentText = "OLD",
                    selStart = 3, selEnd = 3, isPassword = false, isSensitive = false,
                    windowId = 10, eventTimeMs = prevEventTimeA, rootWindowId = 10
                )
            }
            expected.add(Triple(lifeB, APP_B, textB))
            t += 20L
        }

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals("Expected exact 40 independent sessions", 40, rows.size)
        val byLifecycle = rows.associateBy { it.lifecycle_id }
        assertEquals(40, byLifecycle.size)
        for ((lifeId, pkg, text) in expected) {
            val row = byLifecycle[lifeId]
            assertNotNull("Missing row for lifecycle $lifeId", row)
            assertEquals(pkg, row!!.app_package)
            assertEquals(text, row.final_text)
        }
        assertNoRawTextInDiagnostics("ALPHA_MSG_", "BETA_MSG_", "_CONTAM")
    }
}
