package org.fossify.keyboard.services

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.security.MessageDigest
import java.util.Collections
import org.fossify.commons.extensions.getSharedPrefs
import org.fossify.keyboard.extensions.safeStorageContext
import org.fossify.keyboard.helpers.BLOCKED_HISTORY_PACKAGES
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.CaptureDiagnostics.ContextDetectionSource
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldIdentityStatus
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.ImeFieldMetadata
import org.fossify.keyboard.helpers.InputContextExtractor
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.PasswordCaptureService
import org.fossify.keyboard.helpers.RECORD_INPUT_HISTORY
import org.fossify.keyboard.helpers.RecipientContext
import org.fossify.keyboard.helpers.UiNodeSnapshot
import org.fossify.keyboard.helpers.WindowContextSnapshot

/**
 * Opt-in Accessibility observer that provides verified editable-field text state,
 * selection bounds, accurate field identity, and visible conversation/recipient context
 * for local Input History.
 *
 * Strictly avoids full-screen scraping, sensitive/password/OTP/payment fields,
 * own-app PIN/search fields, message history bubbles, and holding AccessibilityNodeInfo references.
 */
class InputHistoryAccessibilityService : AccessibilityService() {

    data class NodeContextSnapshot(
        val packageName: String,
        val fieldKey: String,
        val text: String?,
        val selStart: Int,
        val selEnd: Int,
        val isPassword: Boolean,
        val isSensitive: Boolean,
        val isEditable: Boolean,
        val fieldHint: String?,
        val fieldLabel: String?,
        val viewIdName: String?,
        val fieldClassification: CaptureDiagnostics.FieldClassification,
        val fieldConfidence: Float,
        val inputType: Int = 0,
        val identityStatus: FieldIdentityStatus = FieldIdentityStatus.UNAVAILABLE,
        val detectionSource: ContextDetectionSource = ContextDetectionSource.ACCESSIBILITY,
        val recipientContext: RecipientContext = RecipientContext.UNKNOWN,
        val windowId: Int = -1
    )

    internal data class AccessibilityConfigSnapshot(
        val recordInputHistory: Boolean,
        val blockedHistoryPackages: Set<String>
    )

    @Volatile
    private var lastContentScanRealtimeMs: Long = 0L

    @Volatile
    private var lastObservedWindowId: Int = -1

    private val configLock = Any()

    @Volatile
    private var configSnapshot: AccessibilityConfigSnapshot? = null

    @Volatile
    private var watchedPrefs: SharedPreferences? = null

    @Volatile
    private var watchedContext: Context? = null

    private val configPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == RECORD_INPUT_HISTORY || key == BLOCKED_HISTORY_PACKAGES) {
            val ctx = watchedContext ?: applicationContext
            if (ctx != null) {
                refreshConfigSnapshot(ctx)
            } else {
                configSnapshot = null
            }
        }
    }

    internal fun getConfigSnapshotForTest(): AccessibilityConfigSnapshot? = configSnapshot

    internal fun ensureConfigObserverAndGetSnapshot(context: Context): AccessibilityConfigSnapshot? {
        val current = configSnapshot
        if (current != null && watchedPrefs != null) {
            return current
        }
        return registerConfigListenerAndRefresh(context)
    }

    private fun registerConfigListenerAndRefresh(context: Context): AccessibilityConfigSnapshot? {
        val appContext = context.applicationContext ?: context
        synchronized(configLock) {
            val prefs = try {
                appContext.safeStorageContext.getSharedPrefs()
            } catch (_: Exception) {
                configSnapshot = null
                return null
            }
            if (watchedPrefs !== prefs) {
                try {
                    watchedPrefs?.unregisterOnSharedPreferenceChangeListener(configPrefListener)
                } catch (_: Exception) {
                }
                prefs.registerOnSharedPreferenceChangeListener(configPrefListener)
                watchedPrefs = prefs
            }
            watchedContext = appContext
            return readAndStoreConfigSnapshotLocked(appContext)
        }
    }

    private fun refreshConfigSnapshot(context: Context): AccessibilityConfigSnapshot? {
        synchronized(configLock) {
            return readAndStoreConfigSnapshotLocked(context)
        }
    }

    private fun readAndStoreConfigSnapshotLocked(context: Context): AccessibilityConfigSnapshot? {
        return try {
            val config = Config.newInstance(context)
            val blockedCopy = Collections.unmodifiableSet(HashSet(config.blockedHistoryPackages))
            AccessibilityConfigSnapshot(
                recordInputHistory = config.recordInputHistory,
                blockedHistoryPackages = blockedCopy
            ).also { configSnapshot = it }
        } catch (_: Exception) {
            configSnapshot = null
            null
        }
    }

    private fun unregisterConfigListener() {
        synchronized(configLock) {
            try {
                watchedPrefs?.unregisterOnSharedPreferenceChangeListener(configPrefListener)
            } catch (_: Exception) {
            }
            watchedPrefs = null
            watchedContext = null
            configSnapshot = null
        }
    }

    @Volatile
    private var lastAcceptedFocusEventTimeMs: Long = 0L

    @Volatile
    private var lastPasswordFieldPkg: String = ""

    @Volatile
    private var lastPasswordWindowId: Int = -1

    @Volatile
    private var lastPasswordBounds: Rect? = null

    internal data class EventGuardResult(
        val accepted: Boolean,
        val reason: String
    )

    companion object {
        private const val MAX_TRAVERSAL_NODES = 80
        private const val MAX_TRAVERSAL_DEPTH = 12
        private const val MIN_CONTENT_SCAN_INTERVAL_MS = 400L

        private val SENSITIVE_FIELD_REGEX = Regex(
            """\b(password|passwd|pwd|pass\s*word|passcode|pin|pin\s*code|otp|2fa|one\s*[-_]?\s*time\s*[-_]?\s*code|cvv|cvc|card\s*number|credit\s*card|debit\s*card|payment|iban|security\s*code|verification\s*code|secret|credential)\b""",
            RegexOption.IGNORE_CASE
        )

        private val NON_PASSWORD_SENSITIVE_FIELD_REGEX = Regex(
            """\b(passcode|pin|pin\s*code|otp|2fa|one\s*[-_]?\s*time\s*[-_]?\s*code|cvv|cvc|card\s*number|credit\s*card|debit\s*card|payment|iban|security\s*code|verification\s*code|secret|credential)\b""",
            RegexOption.IGNORE_CASE
        )

        private val TRANSIENT_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller"
        )

        /**
         * Pure check verifying that an Accessibility event source and the active root refer
         * to the same verified window and non-transient app package before forming one snapshot.
         */
        internal fun evaluateSourceAndRootConsistency(
            eventPkg: String,
            sourcePkg: String,
            sourceWindowId: Int,
            rootPkg: String,
            rootWindowId: Int,
            ownPackageName: String
        ): EventGuardResult {
            val isRealRootPkg = rootPkg.isNotEmpty() &&
                rootPkg !in TRANSIENT_SYSTEM_PACKAGES &&
                rootPkg != ownPackageName
            if (sourceWindowId != -1 && rootWindowId != -1 && sourceWindowId != rootWindowId) {
                return EventGuardResult(false, "source_root_window_mismatch")
            }
            if (isRealRootPkg && sourcePkg.isNotEmpty() && sourcePkg != rootPkg) {
                return EventGuardResult(false, "source_root_package_mismatch")
            }
            if (isRealRootPkg && eventPkg.isNotEmpty() && eventPkg != rootPkg) {
                return EventGuardResult(false, "event_root_package_mismatch")
            }
            return EventGuardResult(true, "ok")
        }

        /**
         * Pure stale-event guard applied to ALL focus/window transitions (both editable and non-editable).
         */
        internal fun evaluateFocusEventStaleness(
            nodePkg: String,
            sourceWindowId: Int,
            rootPkg: String,
            rootWindowId: Int,
            ownPackageName: String,
            eventTimeMs: Long,
            lastAcceptedFocusEventTimeMs: Long,
            recentImePkg: String?,
            activeEnginePkg: String
        ): EventGuardResult {
            if (eventTimeMs > 0L && lastAcceptedFocusEventTimeMs > 0L && eventTimeMs < lastAcceptedFocusEventTimeMs) {
                return EventGuardResult(false, "out_of_order_focus_event")
            }
            if (sourceWindowId != -1 && rootWindowId != -1 && sourceWindowId != rootWindowId) {
                return EventGuardResult(false, "focus_source_root_window_mismatch")
            }
            val isRealRootPkg = rootPkg.isNotEmpty() &&
                rootPkg !in TRANSIENT_SYSTEM_PACKAGES &&
                rootPkg != ownPackageName
            if (isRealRootPkg && rootPkg != nodePkg) {
                return EventGuardResult(false, "focus_stale_for_current_root")
            }
            val rootConfirmedNewPkg = rootPkg.isNotEmpty() && rootPkg == nodePkg
            val isStaleForActiveIme = !rootConfirmedNewPkg &&
                !recentImePkg.isNullOrEmpty() &&
                recentImePkg != nodePkg &&
                recentImePkg == activeEnginePkg
            if (isStaleForActiveIme) {
                return EventGuardResult(false, "focus_stale_for_active_ime")
            }
            return EventGuardResult(true, "ok")
        }

        internal fun isInputTypePasswordOrSensitive(inputType: Int): Pair<Boolean, Boolean> {
            val inputClass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val isPwd = when (inputClass) {
                InputType.TYPE_CLASS_TEXT -> {
                    variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                }
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
            val isNumericPin = inputClass == InputType.TYPE_CLASS_NUMBER &&
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            return isPwd to isNumericPin
        }

        internal fun isMetadataSensitive(
            viewIdName: String?,
            hintText: String?,
            contentDesc: String?,
            autofillHints: Array<String>? = null
        ): Boolean {
            if (autofillHints != null) {
                for (hint in autofillHints) {
                    val norm = hint.replace('_', ' ').replace('-', ' ')
                    if (SENSITIVE_FIELD_REGEX.containsMatchIn(norm)) return true
                }
            }
            val combined = buildString {
                if (!viewIdName.isNullOrEmpty()) append(viewIdName).append(' ')
                if (!hintText.isNullOrEmpty()) append(hintText).append(' ')
                if (!contentDesc.isNullOrEmpty()) append(contentDesc)
            }.replace('_', ' ').replace('-', ' ')

            return combined.isNotBlank() && SENSITIVE_FIELD_REGEX.containsMatchIn(combined)
        }

        internal fun isMetadataNonPasswordSensitive(
            viewIdName: String?,
            hintText: String?,
            contentDesc: String?,
            autofillHints: Array<String>? = null
        ): Boolean {
            if (autofillHints != null) {
                for (hint in autofillHints) {
                    val norm = hint.replace('_', ' ').replace('-', ' ')
                    if (NON_PASSWORD_SENSITIVE_FIELD_REGEX.containsMatchIn(norm)) return true
                }
            }
            val combined = buildString {
                if (!viewIdName.isNullOrEmpty()) append(viewIdName).append(' ')
                if (!hintText.isNullOrEmpty()) append(hintText).append(' ')
                if (!contentDesc.isNullOrEmpty()) append(contentDesc)
            }.replace('_', ' ').replace('-', ' ')

            return combined.isNotBlank() && NON_PASSWORD_SENSITIVE_FIELD_REGEX.containsMatchIn(combined)
        }

        internal data class AccessibilitySensitivityResult(
            val isPassword: Boolean,
            val isSensitive: Boolean
        )

        internal fun classifyAccessibilityFieldSensitivity(
            nodeIsPassword: Boolean,
            typePwd: Boolean,
            typePin: Boolean,
            eventIsPassword: Boolean,
            viewIdName: String?,
            hintText: String?,
            contentDesc: String?,
            labeledByRawText: String?,
            labeledByViewId: String? = null,
            parentWrapperHintOrDesc: String? = null,
            matchesRememberedPasswordBounds: Boolean = false
        ): AccessibilitySensitivityResult {
            val isNonPwdMetaSensitive = isMetadataNonPasswordSensitive(viewIdName, hintText, contentDesc) ||
                isMetadataNonPasswordSensitive(labeledByViewId, labeledByRawText, parentWrapperHintOrDesc)
            val isPwdMeta = PasswordCaptureService.isPasswordMetadataText(
                fieldName = viewIdName,
                hintText = hintText,
                label = listOfNotNull(contentDesc, labeledByRawText, parentWrapperHintOrDesc).joinToString(" ").ifBlank { null }
            ) || isMetadataSensitive(viewIdName, hintText, contentDesc) ||
                isMetadataSensitive(labeledByViewId, labeledByRawText, parentWrapperHintOrDesc)
            val isPassword = nodeIsPassword ||
                typePwd ||
                eventIsPassword ||
                matchesRememberedPasswordBounds ||
                (!isNonPwdMetaSensitive && isPwdMeta)
            val isSensitive = typePin || isNonPwdMetaSensitive
            return AccessibilitySensitivityResult(isPassword = isPassword, isSensitive = isSensitive)
        }

        internal fun buildFieldKey(
            viewIdName: String?,
            className: String?,
            hintText: String?,
            inputType: Int
        ): String {
            val raw = "${viewIdName ?: ""}|${className ?: ""}|${hintText ?: ""}|$inputType"
            return try {
                val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
                buildString(16) {
                    for (i in 0 until 8) {
                        val b = digest[i].toInt() and 0xFF
                        if (b < 0x10) append('0')
                        append(Integer.toHexString(b))
                    }
                }
            } catch (_: Exception) {
                raw.hashCode().toString()
            }
        }

        private fun isScrollableListClass(className: String?, node: AccessibilityNodeInfo): Boolean {
            val cls = className?.lowercase().orEmpty()
            if (cls.contains("recyclerview") || cls.contains("listview") || cls.contains("abslistview")) {
                return true
            }
            return try {
                node.isScrollable && node.collectionInfo != null
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Captures a bounded, privacy-filtered immutable snapshot of the active window hierarchy
         * without retaining any AccessibilityNodeInfo references.
         */
        internal fun buildWindowContextSnapshot(
            rootNode: AccessibilityNodeInfo?,
            focusedNode: AccessibilityNodeInfo,
            packageName: String
        ): WindowContextSnapshot {
            val nodes = ArrayList<UiNodeSnapshot>(32)
            var focusedIndex = -1
            val rootRect = Rect()
            var windowId = -1
            var windowTitle: String? = null

            val rootRef = rootNode ?: focusedNode
            try {
                rootRef.getBoundsInScreen(rootRect)
                windowId = rootRef.windowId
            } catch (_: Exception) {
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                var windowInfo: AccessibilityWindowInfo? = null
                try {
                    windowInfo = rootRef.window
                    windowTitle = windowInfo?.title?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                } catch (_: Exception) {
                } finally {
                    safeRecycleWindow(windowInfo)
                }
            }
            if (windowId == -1) {
                windowId = try { focusedNode.windowId } catch (_: Exception) { -1 }
            }

            if (rootNode == null) {
                val snap = toUiNodeSnapshot(
                    node = focusedNode,
                    nodeIndex = 0,
                    parentIndex = -1,
                    depth = 0,
                    fallbackPkg = packageName,
                    isInsideScrollableList = false,
                    overrideFocused = true
                )
                nodes.add(snap)
                return WindowContextSnapshot(
                    packageName = packageName,
                    windowId = windowId,
                    windowTitle = windowTitle,
                    windowHeightPx = rootRect.bottom.coerceAtLeast(0),
                    focusedNodeIndex = 0,
                    nodes = nodes
                )
            }

            data class QueueEntry(
                val node: AccessibilityNodeInfo,
                val parentIndex: Int,
                val depth: Int,
                val insideList: Boolean,
                val ownsNode: Boolean
            )

            val queue = ArrayDeque<QueueEntry>()
            queue.addLast(QueueEntry(rootNode, -1, 0, false, false))

            while (queue.isNotEmpty() && nodes.size < MAX_TRAVERSAL_NODES) {
                val current = queue.removeFirst()
                val n = current.node
                try {
                    val isFocusedTarget = (n == focusedNode) || try { n.isFocused && n.isEditable } catch (_: Exception) { false }
                    val nodeIndex = nodes.size
                    if (isFocusedTarget && (focusedIndex == -1 || n == focusedNode)) {
                        focusedIndex = nodeIndex
                    }

                    val uiSnap = toUiNodeSnapshot(
                        node = n,
                        nodeIndex = nodeIndex,
                        parentIndex = current.parentIndex,
                        depth = current.depth,
                        fallbackPkg = packageName,
                        isInsideScrollableList = current.insideList,
                        overrideFocused = isFocusedTarget
                    )
                    nodes.add(uiSnap)

                    val childInsideList = current.insideList || isScrollableListClass(uiSnap.className, n)
                    if (current.depth < MAX_TRAVERSAL_DEPTH && nodes.size + queue.size < MAX_TRAVERSAL_NODES) {
                        val childCount = try { n.childCount } catch (_: Exception) { 0 }
                        for (i in 0 until childCount) {
                            if (nodes.size + queue.size >= MAX_TRAVERSAL_NODES) break
                            val child = try { n.getChild(i) } catch (_: Exception) { null } ?: continue
                            queue.addLast(QueueEntry(child, nodeIndex, current.depth + 1, childInsideList, true))
                        }
                    }
                } finally {
                    if (current.ownsNode && current.node !== focusedNode && current.node !== rootNode) {
                        safeRecycleStatic(current.node)
                    }
                }
            }

            // Recycle any queued children we didn't visit due to MAX_TRAVERSAL_NODES cap
            while (queue.isNotEmpty()) {
                val leftover = queue.removeFirst()
                if (leftover.ownsNode && leftover.node !== focusedNode && leftover.node !== rootNode) {
                    safeRecycleStatic(leftover.node)
                }
            }

            // Ensure focusedNode is always included even if window tree exceeded MAX_TRAVERSAL_NODES
            if (focusedIndex == -1) {
                focusedIndex = nodes.size
                nodes.add(
                    toUiNodeSnapshot(
                        node = focusedNode,
                        nodeIndex = focusedIndex,
                        parentIndex = -1,
                        depth = 0,
                        fallbackPkg = packageName,
                        isInsideScrollableList = false,
                        overrideFocused = true
                    )
                )
            }

            return WindowContextSnapshot(
                packageName = packageName,
                windowId = windowId,
                windowTitle = windowTitle,
                windowHeightPx = rootRect.bottom.coerceAtLeast(0),
                focusedNodeIndex = focusedIndex,
                nodes = nodes
            )
        }

        private fun toUiNodeSnapshot(
            node: AccessibilityNodeInfo,
            nodeIndex: Int,
            parentIndex: Int,
            depth: Int,
            fallbackPkg: String,
            isInsideScrollableList: Boolean,
            overrideFocused: Boolean
        ): UiNodeSnapshot {
            val inputType = try { node.inputType } catch (_: Exception) { 0 }
            val (typePwd, typePin) = isInputTypePasswordOrSensitive(inputType)
            val viewId = try { node.viewIdResourceName } catch (_: Exception) { null }
            val className = try { node.className?.toString() } catch (_: Exception) { null }
            val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try { node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() } } catch (_: Exception) { null }
            } else null
            val contentDesc = try { node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() } } catch (_: Exception) { null }
            val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try { node.paneTitle?.toString()?.trim()?.takeIf { it.isNotEmpty() } } catch (_: Exception) { null }
            } else null

            val isSensitive = try { node.isPassword } catch (_: Exception) { false } ||
                typePwd ||
                typePin ||
                isMetadataSensitive(viewId, hintText, contentDesc)

            val isEditable = try { node.isEditable } catch (_: Exception) { false }
            val isShowingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                try { node.isShowingHintText } catch (_: Exception) { false }

            val labeledByText = readLabeledByText(node)

            val nodeText = if (isSensitive) {
                null
            } else {
                try { node.text?.toString() } catch (_: Exception) { null }
            }

            val rect = Rect()
            try { node.getBoundsInScreen(rect) } catch (_: Exception) {}

            return UiNodeSnapshot(
                nodeIndex = nodeIndex,
                parentIndex = parentIndex,
                depth = depth,
                packageName = try { node.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }.ifEmpty { fallbackPkg },
                className = className,
                viewIdResourceName = viewId,
                text = nodeText,
                hintText = if (isSensitive) null else hintText,
                contentDescription = if (isSensitive) null else contentDesc,
                paneTitle = if (isSensitive) null else paneTitle,
                labeledByText = if (isSensitive) null else labeledByText,
                inputType = inputType,
                isEditable = isEditable,
                isFocused = overrideFocused || try { node.isFocused } catch (_: Exception) { false },
                isPassword = isSensitive,
                isShowingHintText = isShowingHint,
                isMultiLine = (try { node.isMultiLine } catch (_: Exception) { false }) ||
                    ((inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0),
                isClickable = try { node.isClickable } catch (_: Exception) { false },
                isInsideScrollableList = isInsideScrollableList,
                topPx = rect.top,
                bottomPx = rect.bottom
            )
        }

        private fun readLabeledByRawInfo(node: AccessibilityNodeInfo): Pair<String?, String?> {
            var labelNode: AccessibilityNodeInfo? = null
            return try {
                labelNode = node.labeledBy ?: return null to null
                if (labelNode.isPassword) return null to labelNode.viewIdResourceName
                val raw = labelNode.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: labelNode.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                raw to labelNode.viewIdResourceName
            } catch (_: Exception) {
                null to null
            } finally {
                safeRecycleStatic(labelNode)
            }
        }

        private fun readLabeledByText(node: AccessibilityNodeInfo): String? {
            val (raw, labelViewId) = readLabeledByRawInfo(node)
            return raw?.takeIf { it.isNotEmpty() && !isMetadataSensitive(labelViewId, it, null) }
        }

        @Suppress("DEPRECATION")
        private fun safeRecycleStatic(node: AccessibilityNodeInfo?) {
            if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                try {
                    node.recycle()
                } catch (_: Exception) {
                }
            }
        }

        @Suppress("DEPRECATION")
        private fun safeRecycleWindow(window: AccessibilityWindowInfo?) {
            if (window != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                try {
                    window.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val appContext = applicationContext ?: this
        registerConfigListenerAndRefresh(appContext)
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        CaptureDiagnostics.record(
            CaptureDiagnostics.CaptureDiagnosticEvent(
                source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                eventType = "service_connected",
                sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                timestamp = System.currentTimeMillis(),
                failureCategory = CaptureDiagnostics.FailureCategory.NONE,
                captureConfidence = 1.0f,
                decisionReason = CaptureDiagnostics.ReasonCode.ACCESSIBILITY_CONNECTED
            )
        )
    }

    override fun onInterrupt() {
        // No ongoing speech/feedback to interrupt
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        unregisterConfigListener()
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        CaptureDiagnostics.record(
            CaptureDiagnostics.CaptureDiagnosticEvent(
                source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                eventType = "service_disconnected",
                sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                timestamp = System.currentTimeMillis(),
                eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                failureCategory = CaptureDiagnostics.FailureCategory.NONE,
                captureConfidence = 0f,
                decisionReason = CaptureDiagnostics.ReasonCode.ACCESSIBILITY_DISCONNECTED
            )
        )
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unregisterConfigListener()
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val appContext = applicationContext ?: this
        val configSnapshot = ensureConfigObserverAndGetSnapshot(appContext) ?: return
        if (!configSnapshot.recordInputHistory) return

        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty()) return

        // Fast-path: never capture inside the keyboard app itself (History search, PIN/vault, Settings)
        if (pkg == appContext.packageName) {
            return
        }

        // Fast-path: ignore blocked apps without touching node contents
        if (pkg in configSnapshot.blockedHistoryPackages) {
            InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                context = appContext,
                packageName = pkg,
                reason = "excluded_package"
            )
            return
        }

        if (InputHistoryRecordingEngine.isIncognitoImeActive) {
            InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                context = appContext,
                packageName = pkg,
                reason = "incognito_ime"
            )
            return
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> handleTextChangedEvent(appContext, event, pkg)
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> handleSelectionChangedEvent(appContext, event, pkg)
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> handleFocusOrWindowChangedEvent(appContext, event, pkg)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> handleWindowContentChangedEvent(appContext, event, pkg)
        }
    }

    private fun handleTextChangedEvent(context: Context, event: AccessibilityEvent, pkg: String) {
        var sourceNode: AccessibilityNodeInfo? = null
        var fallbackFocusedNode: AccessibilityNodeInfo? = null
        var rootNode: AccessibilityNodeInfo? = null
        try {
            sourceNode = event.source
            val eventTimeMs = event.eventTime
            val receiveTimeMs = System.currentTimeMillis()
            val eventRootNode = try { rootInActiveWindow } catch (_: Exception) { null }
            rootNode = eventRootNode
            val rootWinId = try { eventRootNode?.windowId ?: -1 } catch (_: Exception) { -1 }
            val rootPkg = try { eventRootNode?.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }

            val snapshot = if (sourceNode != null) {
                val srcWinId = try { sourceNode.windowId } catch (_: Exception) { -1 }
                val srcPkg = try { sourceNode.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }
                val consistency = evaluateSourceAndRootConsistency(
                    eventPkg = pkg,
                    sourcePkg = srcPkg,
                    sourceWindowId = srcWinId,
                    rootPkg = rootPkg,
                    rootWindowId = rootWinId,
                    ownPackageName = context.packageName
                )
                if (!consistency.accepted) {
                    CaptureDiagnostics.record(
                        CaptureDiagnostics.CaptureDiagnosticEvent(
                            source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                            eventType = "text_changed_rejected_stale",
                            sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                            timestamp = receiveTimeMs,
                            monotonicTimestampMs = eventTimeMs,
                            eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                            failureCategory = CaptureDiagnostics.FailureCategory.APP_TRANSITION,
                            decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                            detail = "pkg=$pkg srcWin=$srcWinId rootWin=$rootWinId gen=${InputHistoryRecordingEngine.currentTransitionGeneration} stale=true reason=${consistency.reason}"
                        )
                    )
                    return
                }
                val windowSwitched = srcWinId != -1 && srcWinId != lastObservedWindowId
                val windowSnapshot = if (windowSwitched) {
                    buildWindowContextSnapshot(rootNode, sourceNode, pkg)
                } else {
                    null
                }
                val initialSnap = extractNodeSnapshot(sourceNode, pkg, event, windowSnapshot)
                val resolvedSnap = if (!initialSnap.isEditable) {
                    fallbackFocusedNode = rootNode?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val fb = fallbackFocusedNode
                    val fbWinId = try { fb?.windowId ?: -1 } catch (_: Exception) { -1 }
                    val fbPkg = try { fb?.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }
                    val fbMatches = fb != null &&
                        fb !== sourceNode &&
                        (fbWinId == -1 || rootWinId == -1 || fbWinId == rootWinId) &&
                        (fbPkg.isEmpty() || fbPkg == pkg) &&
                        try { fb.isEditable } catch (_: Exception) { false }
                    if (fbMatches) {
                        val fbWinSnap = buildWindowContextSnapshot(rootNode, fb, pkg)
                        extractNodeSnapshot(fb, pkg, event, fbWinSnap)
                    } else {
                        initialSnap
                    }
                } else {
                    initialSnap
                }
                if (windowSwitched && resolvedSnap.isEditable && !resolvedSnap.isPassword && !resolvedSnap.isSensitive) {
                    lastObservedWindowId = srcWinId
                }
                resolvedSnap
            } else {
                // Node unavailable: inspect event metadata carefully without inventing text
                if (event.isPassword) {
                    InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                        context = context,
                        packageName = pkg,
                        reason = "event_password"
                    )
                    return
                }
                val eventText = event.text?.joinToString("")
                if (eventText == null) {
                    CaptureDiagnostics.record(
                        CaptureDiagnostics.CaptureDiagnosticEvent(
                            source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                            eventType = "text_changed_no_source_no_text",
                            sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                            timestamp = System.currentTimeMillis(),
                            failureCategory = CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                            captureConfidence = 0.2f,
                            detail = "pkg=$pkg"
                        )
                    )
                    if (pkg == InputHistoryRecordingEngine.currentPackage &&
                        InputHistoryRecordingEngine.isRecordingActive &&
                        !InputHistoryRecordingEngine.isCurrentSessionPassword &&
                        (event.addedCount > 0 || event.removedCount > 0)
                    ) {
                        InputHistoryRecordingEngine.onAccessibilityFieldUnexposed(pkg, "")
                    }
                    return
                }
                NodeContextSnapshot(
                    packageName = pkg,
                    fieldKey = buildFieldKey(null, event.className?.toString(), null, 0),
                    text = eventText,
                    selStart = event.fromIndex.takeIf { it >= 0 }?.let { it + event.addedCount } ?: -1,
                    selEnd = event.fromIndex.takeIf { it >= 0 }?.let { it + event.addedCount } ?: -1,
                    isPassword = event.isPassword,
                    isSensitive = false,
                    isEditable = true,
                    fieldHint = null,
                    fieldLabel = null,
                    viewIdName = null,
                    fieldClassification = CaptureDiagnostics.FieldClassification.UNKNOWN,
                    fieldConfidence = 0.3f,
                    identityStatus = FieldIdentityStatus.UNAVAILABLE,
                    detectionSource = ContextDetectionSource.ACCESSIBILITY,
                    recipientContext = RecipientContext.UNKNOWN,
                    windowId = event.windowId
                )
            }

            if (snapshot.isPassword || snapshot.isSensitive) {
                InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                    context = context,
                    packageName = pkg,
                    reason = if (snapshot.isPassword) "password_field" else "sensitive_field"
                )
                return
            }

            if (!snapshot.isEditable) {
                if (pkg == InputHistoryRecordingEngine.currentPackage &&
                    InputHistoryRecordingEngine.isRecordingActive &&
                    !InputHistoryRecordingEngine.isCurrentSessionPassword &&
                    (event.addedCount > 0 || event.removedCount > 0 || !snapshot.text.isNullOrEmpty())
                ) {
                    CaptureDiagnostics.record(
                        CaptureDiagnostics.CaptureDiagnosticEvent(
                            source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                            eventType = "text_changed_non_editable_wrapper",
                            sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                            timestamp = System.currentTimeMillis(),
                            failureCategory = CaptureDiagnostics.FailureCategory.FIELD_NOT_EXPOSED,
                            captureConfidence = 0.3f,
                            detail = "pkg=$pkg"
                        )
                    )
                    InputHistoryRecordingEngine.onAccessibilityFieldUnexposed(pkg, snapshot.fieldKey)
                }
                return
            }

            val observedText = snapshot.text
            if (observedText == null) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                        eventType = "text_changed_unexposed",
                        sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                        timestamp = System.currentTimeMillis(),
                        failureCategory = CaptureDiagnostics.FailureCategory.FIELD_NOT_EXPOSED,
                        captureConfidence = 0.25f,
                        detail = "pkg=$pkg"
                    )
                )
                InputHistoryRecordingEngine.onAccessibilityFieldUnexposed(pkg, snapshot.fieldKey)
                return
            }

            val beforeHint = event.beforeText?.toString()
            InputHistoryRecordingEngine.onAccessibilityTextChanged(
                context = context,
                packageName = pkg,
                fieldKey = snapshot.fieldKey,
                newText = observedText,
                beforeTextHint = beforeHint,
                fromIndexHint = event.fromIndex,
                removedCountHint = event.removedCount,
                addedCountHint = event.addedCount,
                selStart = snapshot.selStart,
                selEnd = snapshot.selEnd,
                isPassword = false,
                isSensitive = false,
                fieldHint = snapshot.fieldHint,
                fieldLabel = snapshot.fieldLabel,
                fieldClassification = snapshot.fieldClassification,
                fieldConfidence = snapshot.fieldConfidence,
                viewIdName = snapshot.viewIdName,
                inputType = snapshot.inputType,
                fieldIdentityStatus = snapshot.identityStatus,
                detectionSource = snapshot.detectionSource,
                recipientContext = snapshot.recipientContext,
                windowId = snapshot.windowId,
                eventTimeMs = eventTimeMs,
                rootWindowId = rootWinId
            )
        } finally {
            safeRecycle(fallbackFocusedNode)
            safeRecycle(rootNode)
            safeRecycle(sourceNode)
        }
    }

    private fun handleSelectionChangedEvent(context: Context, event: AccessibilityEvent, pkg: String) {
        var sourceNode: AccessibilityNodeInfo? = null
        try {
            sourceNode = event.source ?: return
            val snapshot = extractNodeSnapshot(sourceNode, pkg, event)
            if (snapshot.isPassword || snapshot.isSensitive) {
                InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                    context = context,
                    packageName = pkg,
                    reason = if (snapshot.isPassword) "selection_password" else "selection_sensitive"
                )
                return
            }
            if (!snapshot.isEditable) return

            val selStart = snapshot.selStart.takeIf { it >= 0 } ?: event.fromIndex
            val selEnd = snapshot.selEnd.takeIf { it >= 0 } ?: event.toIndex
            InputHistoryRecordingEngine.onAccessibilitySelectionChanged(
                packageName = pkg,
                fieldKey = snapshot.fieldKey,
                selStart = selStart,
                selEnd = selEnd
            )
        } finally {
            safeRecycle(sourceNode)
        }
    }

    private fun handleFocusOrWindowChangedEvent(context: Context, event: AccessibilityEvent, pkg: String) {
        var sourceNode: AccessibilityNodeInfo? = null
        var focusedNode: AccessibilityNodeInfo? = null
        var rootNode: AccessibilityNodeInfo? = null
        var windowFallbackRoot: AccessibilityNodeInfo? = null
        var windowFallbackFocus: AccessibilityNodeInfo? = null
        try {
            sourceNode = event.source
            val eventTimeMs = event.eventTime
            val receiveTimeMs = System.currentTimeMillis()
            rootNode = try { rootInActiveWindow } catch (_: Exception) { null }
            val rootWinId = try { rootNode?.windowId ?: -1 } catch (_: Exception) { -1 }
            val rootPkg = try { rootNode?.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }
            val recentImePkg = InputHistoryRecordingEngine.getActiveImePackageWithin(500L)
            var effectiveRootNode = rootNode
            val candidateNode = if (sourceNode != null && try { sourceNode.isEditable } catch (_: Exception) { false }) {
                sourceNode
            } else {
                focusedNode = rootNode?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focusedNode != null && try { focusedNode.isEditable } catch (_: Exception) { false }) {
                    focusedNode
                } else {
                    val (fbRoot, fbFocus) = findEditableFocusFromWindows(pkg, context.packageName)
                    windowFallbackRoot = fbRoot
                    windowFallbackFocus = fbFocus
                    if (fbFocus != null) {
                        if (fbRoot != null) effectiveRootNode = fbRoot
                        fbFocus
                    } else {
                        null
                    }
                }
            }

            if (candidateNode == null) {
                // On genuine top-level app switch to a window without an editable field (skipping system overlays/IME
                // and stale events from the previous app after IME/window already bound to the new foreground app),
                // let the engine know the user left the previous app if it was from a different package.
                if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    pkg !in TRANSIENT_SYSTEM_PACKAGES
                ) {
                    val guard = evaluateFocusEventStaleness(
                        nodePkg = pkg,
                        sourceWindowId = event.windowId,
                        rootPkg = rootPkg,
                        rootWindowId = rootWinId,
                        ownPackageName = context.packageName,
                        eventTimeMs = eventTimeMs,
                        lastAcceptedFocusEventTimeMs = lastAcceptedFocusEventTimeMs,
                        recentImePkg = recentImePkg,
                        activeEnginePkg = InputHistoryRecordingEngine.currentPackage
                    )
                    if (guard.accepted) {
                        if (eventTimeMs > 0L) lastAcceptedFocusEventTimeMs = eventTimeMs
                        lastObservedWindowId = -1
                        InputHistoryRecordingEngine.onAccessibilityWindowChangedWithoutEditableFocus(
                            context = context,
                            packageName = pkg,
                            eventTimeMs = eventTimeMs,
                            rootWindowId = rootWinId
                        )
                    } else {
                        CaptureDiagnostics.record(
                            CaptureDiagnostics.CaptureDiagnosticEvent(
                                source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                                eventType = "focus_rejected_stale",
                                sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                                timestamp = receiveTimeMs,
                                monotonicTimestampMs = eventTimeMs,
                                eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                                failureCategory = CaptureDiagnostics.FailureCategory.APP_TRANSITION,
                                decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                                detail = "pkg=$pkg srcWin=${event.windowId} rootWin=$rootWinId gen=${InputHistoryRecordingEngine.currentTransitionGeneration} stale=true reason=${guard.reason}"
                            )
                        )
                    }
                }
                return
            }

            val nodePkg = candidateNode.packageName?.toString()?.trim().orEmpty().ifEmpty { pkg }
            if (nodePkg == context.packageName) return

            val candidateWinId = try { candidateNode.windowId } catch (_: Exception) { -1 }
            val effectiveRootWinId = try { effectiveRootNode?.windowId ?: rootWinId } catch (_: Exception) { rootWinId }
            val effectiveRootPkg = try { effectiveRootNode?.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { rootPkg }
            val focusGuard = evaluateFocusEventStaleness(
                nodePkg = nodePkg,
                sourceWindowId = candidateWinId,
                rootPkg = effectiveRootPkg,
                rootWindowId = effectiveRootWinId,
                ownPackageName = context.packageName,
                eventTimeMs = eventTimeMs,
                lastAcceptedFocusEventTimeMs = lastAcceptedFocusEventTimeMs,
                recentImePkg = recentImePkg,
                activeEnginePkg = InputHistoryRecordingEngine.currentPackage
            )
            if (!focusGuard.accepted) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                        eventType = "focus_rejected_stale",
                        sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                        timestamp = receiveTimeMs,
                        monotonicTimestampMs = eventTimeMs,
                        eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                        failureCategory = CaptureDiagnostics.FailureCategory.APP_TRANSITION,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                        detail = "pkg=$nodePkg srcWin=$candidateWinId rootWin=$effectiveRootWinId gen=${InputHistoryRecordingEngine.currentTransitionGeneration} stale=true reason=${focusGuard.reason}"
                    )
                )
                return
            }

            val windowSnapshot = buildWindowContextSnapshot(effectiveRootNode, candidateNode, nodePkg)
            lastObservedWindowId = windowSnapshot.windowId
            if (eventTimeMs > 0L) lastAcceptedFocusEventTimeMs = eventTimeMs

            val snapshot = extractNodeSnapshot(candidateNode, nodePkg, event, windowSnapshot)
            if (snapshot.isPassword || snapshot.isSensitive) {
                InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                    context = context,
                    packageName = nodePkg,
                    reason = if (snapshot.isPassword) "focus_password" else "focus_sensitive"
                )
                return
            }

            if (snapshot.text == null) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                        eventType = "focus_field_unexposed",
                        sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                        timestamp = System.currentTimeMillis(),
                        failureCategory = CaptureDiagnostics.FailureCategory.FIELD_NOT_EXPOSED,
                        captureConfidence = 0.3f,
                        detail = "pkg=$nodePkg"
                    )
                )
                InputHistoryRecordingEngine.onAccessibilityFieldUnexposed(nodePkg, snapshot.fieldKey)
                return
            }

            InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
                context = context,
                packageName = nodePkg,
                fieldKey = snapshot.fieldKey,
                currentText = snapshot.text,
                selStart = snapshot.selStart,
                selEnd = snapshot.selEnd,
                isPassword = false,
                isSensitive = false,
                fieldHint = snapshot.fieldHint,
                fieldLabel = snapshot.fieldLabel,
                fieldClassification = snapshot.fieldClassification,
                fieldConfidence = snapshot.fieldConfidence,
                viewIdName = snapshot.viewIdName,
                inputType = snapshot.inputType,
                fieldIdentityStatus = snapshot.identityStatus,
                detectionSource = snapshot.detectionSource,
                recipientContext = snapshot.recipientContext,
                windowId = snapshot.windowId,
                eventTimeMs = eventTimeMs,
                rootWindowId = effectiveRootWinId
            )
        } finally {
            safeRecycle(windowFallbackFocus)
            safeRecycle(windowFallbackRoot)
            safeRecycle(focusedNode)
            safeRecycle(rootNode)
            safeRecycle(sourceNode)
        }
    }

    private fun findEditableFocusFromWindows(
        preferredPkg: String,
        ownPackageName: String
    ): Pair<AccessibilityNodeInfo?, AccessibilityNodeInfo?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return null to null
        val windowList = try { windows } catch (_: Exception) { null } ?: return null to null
        var bestRoot: AccessibilityNodeInfo? = null
        var bestFocus: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        for (win in windowList) {
            var wRoot: AccessibilityNodeInfo? = null
            var wFocus: AccessibilityNodeInfo? = null
            var keepThisPair = false
            try {
                if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                wRoot = try { win.root } catch (_: Exception) { null } ?: continue
                wFocus = wRoot.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: continue
                if (!try { wFocus.isEditable } catch (_: Exception) { false }) continue
                val wPkg = try { wFocus.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }
                    .ifEmpty { try { wRoot.packageName?.toString()?.trim().orEmpty() } catch (_: Exception) { "" } }
                if (wPkg == ownPackageName || wPkg in TRANSIENT_SYSTEM_PACKAGES) continue

                var score = 0
                if (wPkg == preferredPkg) score += 10
                if (win.isFocused) score += 8
                if (win.isActive) score += 4

                if (score > bestScore) {
                    safeRecycle(bestFocus)
                    safeRecycle(bestRoot)
                    bestRoot = wRoot
                    bestFocus = wFocus
                    bestScore = score
                    keepThisPair = true
                }
            } catch (_: Exception) {
            } finally {
                if (!keepThisPair) {
                    safeRecycle(wFocus)
                    safeRecycle(wRoot)
                }
                safeRecycleWindow(win)
            }
        }
        return bestRoot to bestFocus
    }

    /**
     * Strictly throttled structural context refresh on TYPE_WINDOW_CONTENT_CHANGED.
     * Fires only while recording a non-sensitive session in the active package, ignoring raw typing updates.
     */
    private fun handleWindowContentChangedEvent(context: Context, event: AccessibilityEvent, pkg: String) {
        if (!InputHistoryRecordingEngine.isRecordingActive || InputHistoryRecordingEngine.isCurrentSessionPassword) return
        if (pkg != InputHistoryRecordingEngine.currentPackage) return
        if (event.contentChangeTypes == AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT) return

        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastContentScanRealtimeMs < MIN_CONTENT_SCAN_INTERVAL_MS) return
        lastContentScanRealtimeMs = nowElapsed

        var rootNode: AccessibilityNodeInfo? = null
        var focusedNode: AccessibilityNodeInfo? = null
        try {
            rootNode = try { rootInActiveWindow } catch (_: Exception) { null } ?: return
            focusedNode = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
            if (!focusedNode.isEditable) return

            val nodePkg = focusedNode.packageName?.toString()?.trim().orEmpty().ifEmpty { pkg }
            if (nodePkg != InputHistoryRecordingEngine.currentPackage) return
            val rootWinId = try { rootNode.windowId } catch (_: Exception) { -1 }
            val focusWinId = try { focusedNode.windowId } catch (_: Exception) { -1 }
            if (rootWinId != -1 && focusWinId != -1 && rootWinId != focusWinId) return

            val windowSnapshot = buildWindowContextSnapshot(rootNode, focusedNode, nodePkg)
            lastObservedWindowId = windowSnapshot.windowId

            val snapshot = extractNodeSnapshot(focusedNode, nodePkg, event, windowSnapshot)
            if (snapshot.isPassword || snapshot.isSensitive) {
                InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(
                    context = context,
                    packageName = nodePkg,
                    reason = if (snapshot.isPassword) "content_change_password" else "content_change_sensitive"
                )
                return
            }

            InputHistoryRecordingEngine.onAccessibilityContextUpdated(
                context = context,
                packageName = nodePkg,
                fieldKey = snapshot.fieldKey,
                windowId = snapshot.windowId,
                fieldHint = snapshot.fieldHint,
                fieldLabel = snapshot.fieldLabel,
                fieldClassification = snapshot.fieldClassification,
                fieldConfidence = snapshot.fieldConfidence,
                viewIdName = snapshot.viewIdName,
                inputType = snapshot.inputType,
                fieldIdentityStatus = snapshot.identityStatus,
                detectionSource = snapshot.detectionSource,
                recipientContext = snapshot.recipientContext
            )
        } finally {
            safeRecycle(focusedNode)
            safeRecycle(rootNode)
        }
    }

    internal fun extractNodeSnapshot(
        node: AccessibilityNodeInfo,
        packageName: String,
        event: AccessibilityEvent? = null,
        windowSnapshot: WindowContextSnapshot? = null
    ): NodeContextSnapshot {
        val inputType = node.inputType
        val (typePwd, typePin) = isInputTypePasswordOrSensitive(inputType)
        val viewId = node.viewIdResourceName
        val className = node.className?.toString()
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val contentDesc = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            node.paneTitle?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val (labeledByRaw, labeledByViewId) = readLabeledByRawInfo(node)
        val labeledByText = labeledByRaw?.takeIf { !isMetadataSensitive(labeledByViewId, it, null) }
        val isShowingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        val nodeBounds = Rect().also { r -> try { node.getBoundsInScreen(r) } catch (_: Exception) {} }
        val nodeWinId = windowSnapshot?.windowId?.takeIf { it != -1 } ?: try { node.windowId } catch (_: Exception) { -1 }
        val parentWrapperHint = extractSingleEditableParentLabel(windowSnapshot)
        val matchesRememberedPassword = !nodeBounds.isEmpty &&
            packageName.isNotEmpty() &&
            packageName == lastPasswordFieldPkg &&
            (nodeWinId == -1 || lastPasswordWindowId == -1 || nodeWinId == lastPasswordWindowId) &&
            nodeBounds == lastPasswordBounds
        val sensitivity = classifyAccessibilityFieldSensitivity(
            nodeIsPassword = try { node.isPassword } catch (_: Exception) { false },
            typePwd = typePwd,
            typePin = typePin,
            eventIsPassword = (event?.isPassword == true),
            viewIdName = viewId,
            hintText = hintText,
            contentDesc = contentDesc,
            labeledByRawText = labeledByRaw,
            labeledByViewId = labeledByViewId,
            parentWrapperHintOrDesc = parentWrapperHint,
            matchesRememberedPasswordBounds = matchesRememberedPassword
        )
        val isPassword = sensitivity.isPassword
        val isSensitive = sensitivity.isSensitive
        val isEditable = try { node.isEditable } catch (_: Exception) { false }
        if (isEditable && !nodeBounds.isEmpty) {
            if (isPassword) {
                lastPasswordFieldPkg = packageName
                lastPasswordWindowId = nodeWinId
                lastPasswordBounds = Rect(nodeBounds)
            } else if (!isSensitive) {
                clearRememberedPasswordField()
            }
        }

        val rawNodeText = node.text?.toString()
        val resolvedText: String? = when {
            isPassword || isSensitive -> null
            isShowingHint -> ""
            rawNodeText != null -> rawNodeText
            event?.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && !event.text.isNullOrEmpty() -> {
                val joined = event.text.joinToString("")
                if (hintText != null && joined == hintText) "" else joined
            }
            else -> null
        }

        val selStart = node.textSelectionStart
        val selEnd = node.textSelectionEnd
        val isMultiLine = node.isMultiLine || ((inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0)
        val windowId = windowSnapshot?.windowId?.takeIf { it != -1 } ?: node.windowId
        val imeMeta = InputHistoryRecordingEngine.getCurrentImeMetadataForContext()
            ?.takeIf { it.packageName.isBlank() || it.packageName == packageName }

        val effectiveSnapshot = windowSnapshot ?: WindowContextSnapshot(
            packageName = packageName,
            windowId = windowId,
            focusedNodeIndex = 0,
            nodes = listOf(
                UiNodeSnapshot(
                    nodeIndex = 0,
                    parentIndex = -1,
                    depth = 0,
                    packageName = packageName,
                    className = className,
                    viewIdResourceName = viewId,
                    text = if (isPassword || isSensitive) null else rawNodeText,
                    hintText = if (isPassword || isSensitive) null else hintText,
                    contentDescription = if (isPassword || isSensitive) null else contentDesc,
                    paneTitle = if (isPassword || isSensitive) null else paneTitle,
                    labeledByText = if (isPassword || isSensitive) null else labeledByText,
                    inputType = inputType,
                    isEditable = isEditable,
                    isFocused = true,
                    isPassword = isPassword || isSensitive,
                    isShowingHintText = isShowingHint,
                    isMultiLine = isMultiLine
                )
            )
        )

        val contextResult = if (isPassword || isSensitive) {
            null
        } else {
            InputContextExtractor.extractContext(effectiveSnapshot, imeMeta)
        }

        val fieldKey = buildFieldKey(viewId, className, hintText, inputType)
        val fieldLabel = contextResult?.fieldLabel ?: labeledByText ?: hintText ?: contentDesc ?: paneTitle

        return NodeContextSnapshot(
            packageName = packageName,
            fieldKey = fieldKey,
            text = resolvedText,
            selStart = selStart,
            selEnd = selEnd,
            isPassword = isPassword,
            isSensitive = isSensitive,
            isEditable = isEditable,
            fieldHint = if (isPassword || isSensitive) null else (contextResult?.fieldHint ?: hintText),
            fieldLabel = if (isPassword || isSensitive) null else fieldLabel,
            viewIdName = viewId,
            fieldClassification = contextResult?.fieldType ?: CaptureDiagnostics.FieldClassification.UNKNOWN,
            fieldConfidence = contextResult?.fieldConfidence ?: 0.25f,
            inputType = inputType,
            identityStatus = contextResult?.identityStatus ?: FieldIdentityStatus.UNAVAILABLE,
            detectionSource = contextResult?.detectionSource ?: ContextDetectionSource.ACCESSIBILITY,
            recipientContext = contextResult?.recipientContext ?: RecipientContext.UNKNOWN,
            windowId = windowId
        )
    }

    private fun extractSingleEditableParentLabel(windowSnapshot: WindowContextSnapshot?): String? {
        if (windowSnapshot == null || windowSnapshot.focusedNodeIndex !in windowSnapshot.nodes.indices) return null
        val focused = windowSnapshot.nodes[windowSnapshot.focusedNodeIndex]
        val parentIdx = focused.parentIndex
        if (parentIdx !in windowSnapshot.nodes.indices) return null
        val editableSiblings = windowSnapshot.nodes.count { it.parentIndex == parentIdx && it.isEditable }
        if (editableSiblings > 1) return null
        val parent = windowSnapshot.nodes[parentIdx]
        return listOfNotNull(parent.hintText, parent.contentDescription, parent.viewIdResourceName)
            .joinToString(" ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun clearRememberedPasswordField() {
        lastPasswordFieldPkg = ""
        lastPasswordWindowId = -1
        lastPasswordBounds = null
    }

    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        safeRecycleStatic(node)
    }
}
