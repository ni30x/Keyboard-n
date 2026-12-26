package org.fossify.keyboard.helpers

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.CaptureDiagnostics.ContextDetectionSource
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldIdentityStatus

/**
 * Pure, testable field-identity and recipient-context extractor combining
 * bounded Accessibility node hierarchy cues with IME EditorInfo metadata.
 *
 * Strictly avoids fabricating recipients, treating typed/composer text as recipient,
 * or reading sensitive/password/OTP/incognito contexts.
 */
object InputContextExtractor {

    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val USERNAME_REGEX = Regex("""^@[A-Za-z0-9._\-]{2,64}$""")
    private val TIMESTAMP_REGEX = Regex("""^(\d{1,2}:\d{2}(\s?[APap][Mm])?|\d+[smhdw]\s*(ago)?|today|yesterday)$""", RegexOption.IGNORE_CASE)
    private val SUBTITLE_COUNT_REGEX = Regex("""^\d+\s+(members?|participants?|subscribers?|people|online|unread)""", RegexOption.IGNORE_CASE)
    private val BCC_WORD_REGEX = Regex("""\bbcc\b""")
    private val BCC_SIBLING_REGEX = Regex("""^bcc:?$""", RegexOption.IGNORE_CASE)
    private val CC_WORD_REGEX = Regex("""\bcc\b""")
    private val CC_SIBLING_REGEX = Regex("""^cc:?$""", RegexOption.IGNORE_CASE)
    private val TO_SIBLING_REGEX = Regex("""^to:?$""", RegexOption.IGNORE_CASE)
    private val SUBJECT_WORD_REGEX = Regex("""\bsubject\b""")
    private val SUBJECT_SIBLING_REGEX = Regex("""^subject:?$""", RegexOption.IGNORE_CASE)

    private val BROWSER_PACKAGES = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "com.brave.browser",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.microsoft.emmx",
        "com.duckduckgo.mobile.android",
        "com.sec.android.app.sbrowser",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser"
    )

    private val EMAIL_PACKAGES = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.fsck.k9",
        "net.thunderbird.android",
        "ch.protonmail.android",
        "com.yahoo.mobile.client.android.mail",
        "com.readdle.spark",
        "me.bluemail.mail",
        "org.fossify.mail",
        "com.android.email"
    )

    private val DM_SOCIAL_PACKAGES = setOf(
        "com.instagram.android",
        "com.twitter.android",
        "com.x.android",
        "com.facebook.orca",
        "com.snapchat.android",
        "com.reddit.frontpage",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill"
    )

    private val MESSAGING_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "org.thoughtcrime.securesms",
        "com.google.android.apps.messaging",
        "com.slack",
        "com.discord",
        "com.viber.voip",
        "jp.naver.line.android",
        "com.skype.raider",
        "com.microsoft.teams",
        "im.vector.app"
    )

    private val APP_OR_CHROME_NOISE = setOf(
        "whatsapp", "whatsapp business", "telegram", "telegram x", "instagram", "direct",
        "messenger", "signal", "messages", "gmail", "outlook", "slack", "discord",
        "compose", "new message", "chat", "chats", "inbox", "search", "back",
        "navigate up", "more options", "video call", "voice call", "call", "attach",
        "camera", "emoji", "stickers", "send", "type a message", "message",
        "write a message", "send a message", "add a comment", "subject", "to", "cc", "bcc",
        "recipients", "add recipients", "compose email", "you", "draft", "unread"
    )

    private val STATUS_NOISE_PREFIXES = listOf(
        "online", "offline", "typing", "recording", "last seen", "active now",
        "active ", "connecting", "waiting for network", "tap here for", "end-to-end encrypted"
    )

    private val EXPLICIT_RECIPIENT_ID_TOKENS = listOf(
        "conversation_contact_name", "contact_name", "chat_title", "thread_title",
        "recipient_name", "recipient_title", "dm_title", "peer_name", "user_name",
        "username", "chat_header_title", "header_title", "toolbar_title", "action_bar_title",
        "conversation_title", "channel_name", "group_title"
    )

    private val NON_RECIPIENT_FIELD_TYPES = setOf(
        FieldClassification.URL,
        FieldClassification.WEBSITE_SEARCH,
        FieldClassification.SEARCH,
        FieldClassification.NUMBER
    )

    fun toImeFieldMetadata(editorInfo: EditorInfo?): ImeFieldMetadata? {
        if (editorInfo == null) return null
        val isMultiline = ((editorInfo.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) ||
            ((editorInfo.inputType and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0)
        return ImeFieldMetadata(
            packageName = editorInfo.packageName?.trim().orEmpty(),
            inputType = editorInfo.inputType,
            imeOptions = editorInfo.imeOptions,
            fieldName = editorInfo.fieldName?.trim()?.takeIf { it.isNotEmpty() },
            hintText = editorInfo.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            label = editorInfo.label?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            isMultiLine = isMultiline
        )
    }

    fun classifyFromEditorInfo(attribute: EditorInfo?): Pair<FieldClassification, Float> {
        val meta = toImeFieldMetadata(attribute) ?: return FieldClassification.UNKNOWN to 0.2f
        return classifyFromMetadata(
            packageName = meta.packageName,
            inputType = meta.inputType,
            imeOptions = meta.imeOptions,
            isMultiLine = meta.isMultiLine,
            className = null,
            viewIdName = meta.fieldName,
            hintText = meta.hintText,
            labelText = meta.label
        )
    }

    fun classifyFromMetadata(
        packageName: String,
        inputType: Int,
        imeOptions: Int,
        isMultiLine: Boolean,
        className: String?,
        viewIdName: String?,
        hintText: String?,
        labelText: String?,
        siblingLabels: List<String> = emptyList(),
        hasComposeRecipientsInWindow: Boolean = false,
        hasConversationHeaderInWindow: Boolean = false
    ): Pair<FieldClassification, Float> {
        val pkgLower = packageName.lowercase().trim()
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val imeAction = imeOptions and EditorInfo.IME_MASK_ACTION

        val hintLower = hintText?.lowercase()?.trim().orEmpty()
        val labelLower = labelText?.lowercase()?.trim().orEmpty()
        val idLower = viewIdName?.lowercase()?.trim().orEmpty()
        val shortId = idLower.substringAfterLast('/')
        val classLower = className?.lowercase().orEmpty()
        val combinedLabels = listOf(hintLower, labelLower) + siblingLabels.map { it.lowercase().trim() }
        val combinedText = (combinedLabels + shortId).filter { it.isNotEmpty() }.joinToString(" ")

        val isBrowser = pkgLower in BROWSER_PACKAGES ||
            pkgLower.contains("browser") ||
            pkgLower.contains("chrome") ||
            pkgLower.contains("firefox")
        val isEmailApp = pkgLower in EMAIL_PACKAGES || pkgLower.contains("mail") || hasComposeRecipientsInWindow
        val isDmSocialApp = pkgLower in DM_SOCIAL_PACKAGES
        val isMessagingApp = pkgLower in MESSAGING_PACKAGES

        val isWebView = classLower.contains("webview") ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT

        val hasOmniboxId = shortId.contains("url_bar") ||
            shortId.contains("address_bar") ||
            shortId.contains("omnibox") ||
            shortId.contains("location_bar") ||
            shortId == "url" ||
            shortId.endsWith("_url") ||
            shortId.contains("url_field")

        val hasUrlHint = hintLower.contains("web address") ||
            hintLower.contains("enter url") ||
            hintLower.contains("search or type url") ||
            hintLower.contains("search or enter address") ||
            hintLower == "url" ||
            labelLower == "address bar"

        // 1. Browser URL vs Website Search
        if (variation == InputType.TYPE_TEXT_VARIATION_URI || hasOmniboxId || hasUrlHint) {
            return FieldClassification.URL to 0.92f
        }

        val hasSearchCue = imeAction == EditorInfo.IME_ACTION_SEARCH ||
            hintLower.contains("search") ||
            labelLower.contains("search") ||
            shortId.contains("search") ||
            shortId == "q" ||
            shortId == "query"

        if (isBrowser && !hasOmniboxId) {
            if (hasSearchCue || isWebView) {
                if (hasSearchCue) {
                    return FieldClassification.WEBSITE_SEARCH to 0.90f
                }
            }
        }

        if (hasSearchCue && !isMessagingApp && !isEmailApp) {
            return if (isWebView) {
                FieldClassification.WEBSITE_SEARCH to 0.88f
            } else {
                FieldClassification.SEARCH to 0.90f
            }
        }
        if (hasSearchCue) {
            return FieldClassification.SEARCH to 0.88f
        }

        // 2. Email Compose Specific Fields (To / CC / BCC / Subject / Body)
        val hasBccCue = BCC_WORD_REGEX.containsMatchIn(labelLower) ||
            BCC_WORD_REGEX.containsMatchIn(hintLower) ||
            shortId == "bcc" || shortId.startsWith("bcc_") || shortId.endsWith("_bcc") ||
            siblingLabels.any { BCC_SIBLING_REGEX.matches(it.trim()) }
        if (hasBccCue) return FieldClassification.EMAIL_RECIPIENT_BCC to 0.92f

        val hasCcCue = CC_WORD_REGEX.containsMatchIn(labelLower) ||
            CC_WORD_REGEX.containsMatchIn(hintLower) ||
            shortId == "cc" || shortId.startsWith("cc_") || shortId.endsWith("_cc") ||
            siblingLabels.any { CC_SIBLING_REGEX.matches(it.trim()) }
        if (hasCcCue) return FieldClassification.EMAIL_RECIPIENT_CC to 0.92f

        val hasToCue = labelLower == "to" || labelLower == "to:" ||
            hintLower == "to" || hintLower == "recipients" || hintLower.contains("add recipients") ||
            shortId == "to" || shortId == "to_content" || shortId == "recipients" ||
            shortId.contains("recipient") ||
            siblingLabels.any { TO_SIBLING_REGEX.matches(it.trim()) }
        if (hasToCue) return FieldClassification.EMAIL_RECIPIENT_TO to 0.92f

        val hasSubjectCue = SUBJECT_WORD_REGEX.containsMatchIn(labelLower) ||
            SUBJECT_WORD_REGEX.containsMatchIn(hintLower) ||
            shortId.contains("subject") ||
            siblingLabels.any { SUBJECT_SIBLING_REGEX.matches(it.trim()) }
        if (hasSubjectCue) return FieldClassification.EMAIL_SUBJECT to 0.92f

        val hasEmailBodyCue = shortId == "body" || shortId.contains("compose_body") ||
            shortId.contains("email_body") || shortId.contains("message_body") ||
            hintLower.contains("compose email") || hintLower.contains("write email") ||
            (isEmailApp && (isMultiLine || isWebView || classLower.contains("webkit")))
        if (hasEmailBodyCue) return FieldClassification.EMAIL_BODY to 0.90f

        if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            hintLower.contains("email address") ||
            shortId == "email"
        ) {
            return FieldClassification.EMAIL to 0.88f
        }

        // 3. Number / Phone
        if (inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE) {
            return FieldClassification.NUMBER to 0.90f
        }

        // 4. Comment field
        if (hintLower.contains("comment") || labelLower.contains("comment") || shortId.contains("comment")) {
            return FieldClassification.COMMENT_INPUT to 0.86f
        }

        // 5. Direct-message / Messaging composers
        val hasMessageCue = imeAction == EditorInfo.IME_ACTION_SEND ||
            hintLower.contains("message") ||
            hintLower.contains("reply") ||
            hintLower.contains("chat") ||
            shortId.contains("message_input") ||
            shortId.contains("chat_input") ||
            shortId.contains("composer") ||
            shortId == "entry" ||
            shortId.contains("thread_composer") ||
            (isMessagingApp && (isMultiLine || hasConversationHeaderInWindow)) ||
            (isDmSocialApp && (isMultiLine || hasConversationHeaderInWindow || combinedText.contains("direct")))

        if (hasMessageCue) {
            return if (isDmSocialApp) {
                FieldClassification.DM_COMPOSER to 0.90f
            } else {
                FieldClassification.MESSAGE_COMPOSER to 0.88f
            }
        }

        // 6. Multiline / Single-line / Unknown
        if (isMultiLine || (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 ||
            (inputType and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
        ) {
            return FieldClassification.MULTILINE_TEXT to 0.82f
        }

        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            return FieldClassification.SINGLE_LINE_TEXT to 0.78f
        }

        if (isWebView || classLower.contains("edittext") || classLower.contains("textfield")) {
            return FieldClassification.SINGLE_LINE_TEXT to 0.65f
        }

        // Non-standard wrapper/Compose node where neither className nor inputType identifies role
        if (!hintText.isNullOrBlank() || !labelText.isNullOrBlank()) {
            return FieldClassification.SINGLE_LINE_TEXT to 0.58f
        }

        return FieldClassification.UNKNOWN to 0.25f
    }

    /**
     * Combines Accessibility tree context and optional IME metadata into a unified
     * FieldIdentity + RecipientContext result.
     */
    fun extractContext(
        windowSnapshot: WindowContextSnapshot,
        imeMetadata: ImeFieldMetadata? = null,
        timestamp: Long = System.currentTimeMillis()
    ): ExtractedContextResult {
        val pkg = windowSnapshot.packageName.ifBlank { imeMetadata?.packageName.orEmpty() }
        val focused = windowSnapshot.nodes.getOrNull(windowSnapshot.focusedNodeIndex)
            ?: windowSnapshot.nodes.firstOrNull { it.isFocused && it.isEditable }
            ?: windowSnapshot.nodes.firstOrNull { it.isEditable }

        val nodeByIndex = windowSnapshot.nodes.associateBy { it.nodeIndex }

        // Gather structural label cues around focused node (labeledBy, parent wrapper, sibling labels)
        val structuralLabels = ArrayList<String>()
        var primaryLabel: String? = null
        var primaryHint: String? = null
        var viewId: String? = null
        var accInputType = 0
        var accMultiline = false
        var accClassName: String? = null

        if (focused != null) {
            viewId = focused.viewIdResourceName
            accInputType = focused.inputType
            accMultiline = focused.isMultiLine || ((accInputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0)
            accClassName = focused.className
            primaryHint = focused.hintText?.trim()?.takeIf { it.isNotEmpty() }

            if (!focused.labeledByText.isNullOrBlank()) {
                structuralLabels.add(focused.labeledByText.trim())
            }
            if (!focused.contentDescription.isNullOrBlank()) {
                structuralLabels.add(focused.contentDescription.trim())
            }

            // Inspect immediate siblings & parent wrapper labels (common in Compose / Gmail rows / custom wrappers)
            if (focused.parentIndex >= 0) {
                val parent = nodeByIndex[focused.parentIndex]
                if (parent != null) {
                    if (!parent.contentDescription.isNullOrBlank() && parent.contentDescription != focused.text) {
                        structuralLabels.add(parent.contentDescription.trim())
                    }
                    if (!parent.hintText.isNullOrBlank()) {
                        structuralLabels.add(parent.hintText.trim())
                    }
                    if (viewId.isNullOrBlank() && !parent.viewIdResourceName.isNullOrBlank()) {
                        viewId = parent.viewIdResourceName
                    }
                }
                for (sibling in windowSnapshot.nodes) {
                    if (sibling.parentIndex == focused.parentIndex &&
                        sibling.nodeIndex != focused.nodeIndex &&
                        !sibling.isEditable &&
                        !sibling.text.isNullOrBlank()
                    ) {
                        val sibText = sibling.text.trim()
                        if (sibText.length <= 40) {
                            structuralLabels.add(sibText)
                        }
                    }
                }
            }

            primaryLabel = structuralLabels.firstOrNull { it.isNotBlank() }
                ?: primaryHint
                ?: focused.paneTitle?.trim()?.takeIf { it.isNotEmpty() }
        }

        val combinedHint = primaryHint ?: imeMetadata?.hintText
        val combinedLabel = primaryLabel ?: imeMetadata?.label ?: combinedHint
        val combinedInputType = if (accInputType != 0) accInputType else (imeMetadata?.inputType ?: 0)
        val combinedImeOptions = imeMetadata?.imeOptions ?: 0
        val combinedMultiline = accMultiline || (imeMetadata?.isMultiLine == true)
        val combinedViewId = viewId ?: imeMetadata?.fieldName

        val hasEmailSiblingFields = detectEmailComposeStructure(windowSnapshot.nodes)
        val candidateHeader = findConversationHeaderCandidate(windowSnapshot, focused)
        val hasConversationHeader = candidateHeader != null

        val (accClass, accConf) = if (focused != null) {
            classifyFromMetadata(
                packageName = pkg,
                inputType = accInputType,
                imeOptions = 0,
                isMultiLine = accMultiline,
                className = accClassName,
                viewIdName = viewId,
                hintText = primaryHint,
                labelText = primaryLabel,
                siblingLabels = structuralLabels,
                hasComposeRecipientsInWindow = hasEmailSiblingFields,
                hasConversationHeaderInWindow = hasConversationHeader
            )
        } else {
            FieldClassification.UNKNOWN to 0f
        }

        val (imeClass, imeConf) = if (imeMetadata != null) {
            classifyFromMetadata(
                packageName = pkg,
                inputType = imeMetadata.inputType,
                imeOptions = imeMetadata.imeOptions,
                isMultiLine = imeMetadata.isMultiLine,
                className = null,
                viewIdName = imeMetadata.fieldName,
                hintText = imeMetadata.hintText,
                labelText = imeMetadata.label,
                siblingLabels = emptyList(),
                hasComposeRecipientsInWindow = false,
                hasConversationHeaderInWindow = false
            )
        } else {
            FieldClassification.UNKNOWN to 0f
        }

        val (combinedClass, combinedConf) = classifyFromMetadata(
            packageName = pkg,
            inputType = combinedInputType,
            imeOptions = combinedImeOptions,
            isMultiLine = combinedMultiline,
            className = accClassName,
            viewIdName = combinedViewId,
            hintText = combinedHint,
            labelText = combinedLabel,
            siblingLabels = structuralLabels,
            hasComposeRecipientsInWindow = hasEmailSiblingFields,
            hasConversationHeaderInWindow = hasConversationHeader
        )

        val detectionSource = when {
            focused != null && imeMetadata != null -> ContextDetectionSource.COMBINED
            focused != null -> ContextDetectionSource.ACCESSIBILITY
            imeMetadata != null -> ContextDetectionSource.IME
            else -> ContextDetectionSource.UNKNOWN
        }

        // Boost confidence slightly when Accessibility and IME corroborate each other
        val finalConfidence = when {
            accClass != FieldClassification.UNKNOWN && imeClass == accClass -> {
                maxOf(combinedConf, maxOf(accConf, imeConf) + 0.05f).coerceAtMost(1.0f)
            }
            else -> combinedConf
        }

        val identityStatus = when {
            combinedClass == FieldClassification.UNKNOWN || finalConfidence < 0.30f -> FieldIdentityStatus.UNAVAILABLE
            detectionSource == ContextDetectionSource.COMBINED && finalConfidence >= 0.80f -> FieldIdentityStatus.VERIFIED
            finalConfidence >= 0.85f -> FieldIdentityStatus.VERIFIED
            finalConfidence >= 0.55f -> FieldIdentityStatus.PARTIAL
            else -> FieldIdentityStatus.UNCERTAIN
        }

        val recipientContext = if (focused != null && !focused.isPassword) {
            extractRecipientContext(
                windowSnapshot = windowSnapshot,
                focusedNode = focused,
                fieldType = combinedClass,
                timestamp = timestamp
            )
        } else {
            RecipientContext.UNKNOWN
        }

        return ExtractedContextResult(
            fieldType = combinedClass,
            fieldLabel = combinedLabel,
            fieldHint = combinedHint,
            viewIdName = combinedViewId,
            inputType = combinedInputType,
            fieldConfidence = finalConfidence,
            identityStatus = identityStatus,
            detectionSource = detectionSource,
            recipientContext = recipientContext
        )
    }

    private fun detectEmailComposeStructure(nodes: List<UiNodeSnapshot>): Boolean {
        var sawSubject = false
        var sawRecipientLabel = false
        for (n in nodes) {
            val id = n.viewIdResourceName?.lowercase()?.substringAfterLast('/').orEmpty()
            val lbl = (n.hintText ?: n.labeledByText ?: n.text ?: n.contentDescription)?.lowercase()?.trim().orEmpty()
            if (id.contains("subject") || lbl == "subject" || lbl == "subject:") sawSubject = true
            if (id == "to" || id == "to_content" || id == "cc" || id == "bcc" ||
                lbl == "to" || lbl == "to:" || lbl == "cc" || lbl == "bcc"
            ) {
                sawRecipientLabel = true
            }
            if (sawSubject && sawRecipientLabel) return true
        }
        return false
    }

    /**
     * Extracts recipient / username / conversation title following the strict priority order:
     * 1. Explicit recipient nodes in active window
     * 2. Visible conversation title / username in active chat window header
     * 3. Clearly labeled recipient fields & values (e.g., Gmail To/CC/BCC)
     * 4. Otherwise UNKNOWN (caching handled by RecordingEngine)
     */
    fun extractRecipientContext(
        windowSnapshot: WindowContextSnapshot,
        focusedNode: UiNodeSnapshot?,
        fieldType: FieldClassification,
        timestamp: Long = System.currentTimeMillis()
    ): RecipientContext {
        if (fieldType in NON_RECIPIENT_FIELD_TYPES) {
            return RecipientContext.UNKNOWN
        }

        val pkgLower = windowSnapshot.packageName.lowercase().trim()
        val isEmailContext = fieldType in setOf(
            FieldClassification.EMAIL_BODY,
            FieldClassification.EMAIL_SUBJECT,
            FieldClassification.EMAIL_RECIPIENT_TO,
            FieldClassification.EMAIL_RECIPIENT_CC,
            FieldClassification.EMAIL_RECIPIENT_BCC
        ) || pkgLower in EMAIL_PACKAGES || detectEmailComposeStructure(windowSnapshot.nodes)

        val isMessagingOrDmContext = fieldType in setOf(
            FieldClassification.MESSAGE_COMPOSER,
            FieldClassification.DM_COMPOSER
        ) || pkgLower in MESSAGING_PACKAGES || pkgLower in DM_SOCIAL_PACKAGES

        if (!isEmailContext && !isMessagingOrDmContext) {
            return RecipientContext.UNKNOWN
        }

        val contextKey = "${windowSnapshot.packageName}|win:${windowSnapshot.windowId}"

        // Email compose context: prioritize labeled To / CC / BCC recipient fields & chips,
        // NEVER confusing Subject or Email Body text as recipient.
        if (isEmailContext) {
            val emailRecipients = extractEmailComposeRecipients(windowSnapshot, focusedNode)
            if (emailRecipients.isKnown) {
                return emailRecipients.copy(
                    lastVerifiedAt = timestamp,
                    contextKey = "$contextKey|email"
                )
            }
            // If focused specifically on To/CC/BCC and nothing valid entered yet -> UNKNOWN (never use hint)
            if (fieldType in setOf(
                    FieldClassification.EMAIL_RECIPIENT_TO,
                    FieldClassification.EMAIL_RECIPIENT_CC,
                    FieldClassification.EMAIL_RECIPIENT_BCC,
                    FieldClassification.EMAIL_SUBJECT,
                    FieldClassification.EMAIL_BODY
                )
            ) {
                return RecipientContext.UNKNOWN
            }
        }

        // Priority 1: Explicit recipient / chat-title Accessibility nodes
        val explicitCandidate = findExplicitRecipientNodeCandidate(windowSnapshot, focusedNode)
        if (explicitCandidate != null) {
            return buildChatRecipientContext(
                primary = explicitCandidate.primaryText,
                secondaryHandleOrSubtitle = explicitCandidate.secondaryText,
                source = RecipientSource.EXPLICIT_RECIPIENT_NODE,
                sourceDescription = explicitCandidate.sourceTag,
                confidence = if (explicitCandidate.isExplicitId) RecipientConfidence.VERIFIED else RecipientConfidence.HIGH,
                timestamp = timestamp,
                contextKey = "$contextKey|${explicitCandidate.primaryText.lowercase()}"
            )
        }

        // Priority 2: Visible conversation header / toolbar title + optional @username / group count
        val headerCandidate = findConversationHeaderCandidate(windowSnapshot, focusedNode)
        if (headerCandidate != null) {
            return buildChatRecipientContext(
                primary = headerCandidate.primaryText,
                secondaryHandleOrSubtitle = headerCandidate.secondaryText,
                source = RecipientSource.HEADER_TITLE,
                sourceDescription = headerCandidate.sourceTag,
                confidence = RecipientConfidence.HIGH,
                timestamp = timestamp,
                contextKey = "$contextKey|${headerCandidate.primaryText.lowercase()}"
            )
        }

        return RecipientContext.UNKNOWN
    }

    private data class HeaderCandidate(
        val primaryText: String,
        val secondaryText: String?,
        val isExplicitId: Boolean,
        val sourceTag: String
    )

    private fun findExplicitRecipientNodeCandidate(
        snapshot: WindowContextSnapshot,
        focusedNode: UiNodeSnapshot?
    ): HeaderCandidate? {
        val headerNodes = snapshot.nodes.filter { node ->
            isEligibleHeaderCandidate(node, focusedNode, snapshot.windowHeightPx)
        }

        var explicitNode: UiNodeSnapshot? = null
        for (node in headerNodes) {
            val shortId = node.viewIdResourceName?.lowercase()?.substringAfterLast('/').orEmpty()
            if (EXPLICIT_RECIPIENT_ID_TOKENS.any { shortId == it || shortId.contains(it) }) {
                val clean = cleanCandidateText(node)
                if (clean != null) {
                    explicitNode = node
                    break
                }
            }
        }

        if (explicitNode == null) return null
        val primaryText = cleanCandidateText(explicitNode) ?: return null

        // Look for sibling/nearby subtitle (e.g., "@username" or "5 members") in same header area
        val secondaryText = findCompanionSubtitle(headerNodes, explicitNode, primaryText)
        return HeaderCandidate(
            primaryText = primaryText,
            secondaryText = secondaryText,
            isExplicitId = true,
            sourceTag = "explicit_recipient_node"
        )
    }

    private fun findConversationHeaderCandidate(
        snapshot: WindowContextSnapshot,
        focusedNode: UiNodeSnapshot?
    ): HeaderCandidate? {
        val headerNodes = snapshot.nodes.filter { node ->
            isEligibleHeaderCandidate(node, focusedNode, snapshot.windowHeightPx)
        }
        if (headerNodes.isEmpty()) return null

        // Prefer top-most non-button TextView / header label (not inside scrollable message list)
        val sorted = headerNodes.sortedWith(
            compareBy<UiNodeSnapshot> {
                val id = it.viewIdResourceName?.lowercase().orEmpty()
                when {
                    id.contains("title") || id.contains("name") || id.contains("header") -> 0
                    else -> 1
                }
            }.thenBy { it.topPx }
                .thenBy { it.depth }
        )

        for (node in sorted) {
            val clean = cleanCandidateText(node) ?: continue
            // Skip if this looks like a subtitle-only noise line ("5 members") rather than title
            if (SUBTITLE_COUNT_REGEX.containsMatchIn(clean)) continue
            val secondary = findCompanionSubtitle(headerNodes, node, clean)
            return HeaderCandidate(
                primaryText = clean,
                secondaryText = secondary,
                isExplicitId = false,
                sourceTag = "header_title"
            )
        }
        return null
    }

    private fun findCompanionSubtitle(
        headerNodes: List<UiNodeSnapshot>,
        primaryNode: UiNodeSnapshot,
        primaryText: String
    ): String? {
        for (other in headerNodes) {
            if (other.nodeIndex == primaryNode.nodeIndex) continue
            val raw = (other.text ?: other.contentDescription)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (raw.equals(primaryText, ignoreCase = true)) continue
            if (USERNAME_REGEX.matches(raw)) return raw
            if (SUBTITLE_COUNT_REGEX.containsMatchIn(raw)) return raw
            if (raw.lowercase().contains("group") || raw.lowercase().contains("members") || raw.lowercase().contains("participants")) {
                return raw
            }
        }
        return null
    }

    private fun isEligibleHeaderCandidate(
        node: UiNodeSnapshot,
        focusedNode: UiNodeSnapshot?,
        windowHeightPx: Int
    ): Boolean {
        if (node.isPassword || node.isEditable || node.isShowingHintText) return false
        if (focusedNode != null && node.nodeIndex == focusedNode.nodeIndex) return false
        if (node.isInsideScrollableList) return false
        // Exclude bottom-half elements when vertical bounds are known
        if (windowHeightPx > 0 && node.topPx > (windowHeightPx * 0.35f)) return false

        val clsLower = node.className?.lowercase().orEmpty()
        if (clsLower.contains("imagebutton") || clsLower.contains("imageview")) {
            // ImageButtons with "Back", "Call" contentDescription are nav buttons, unless explicit contact id
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            if (EXPLICIT_RECIPIENT_ID_TOKENS.none { id.contains(it) }) {
                return false
            }
        }
        return true
    }

    private fun cleanCandidateText(node: UiNodeSnapshot): String? {
        val candidate = node.text?.trim()?.takeIf { it.isNotEmpty() }
            ?: node.contentDescription?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null

        if (candidate.length < 2 || candidate.length > 80) return null
        if (candidate.contains('\n')) {
            val firstLine = candidate.lineSequence().firstOrNull()?.trim().orEmpty()
            if (firstLine.length < 2 || isNoiseText(firstLine)) return null
            return firstLine
        }
        return if (isNoiseText(candidate)) null else candidate
    }

    private fun isNoiseText(value: String): Boolean {
        val lower = value.trim().lowercase()
        if (lower in APP_OR_CHROME_NOISE) return true
        if (STATUS_NOISE_PREFIXES.any { lower.startsWith(it) }) return true
        if (TIMESTAMP_REGEX.matches(lower)) return true
        if (SUBTITLE_COUNT_REGEX.matches(lower)) return true
        if (lower.startsWith("search ") || lower.startsWith("type a ")) return true
        return false
    }

    private fun buildChatRecipientContext(
        primary: String,
        secondaryHandleOrSubtitle: String?,
        source: RecipientSource,
        sourceDescription: String,
        confidence: RecipientConfidence,
        timestamp: Long,
        contextKey: String
    ): RecipientContext {
        val emailMatch = EMAIL_REGEX.find(primary)?.value
        val isPrimaryUsername = USERNAME_REGEX.matches(primary)
        val secondaryUsername = secondaryHandleOrSubtitle?.takeIf { USERNAME_REGEX.matches(it) }
        val isGroupSubtitle = secondaryHandleOrSubtitle != null &&
            (SUBTITLE_COUNT_REGEX.containsMatchIn(secondaryHandleOrSubtitle) ||
                secondaryHandleOrSubtitle.lowercase().contains("group") ||
                secondaryHandleOrSubtitle.lowercase().contains("members") ||
                secondaryHandleOrSubtitle.lowercase().contains("participants"))

        return when {
            emailMatch != null -> RecipientContext(
                recipientType = RecipientType.EMAIL_ADDRESS,
                displayName = primary.substringBefore('<').trim().takeIf { it.isNotEmpty() && it != emailMatch },
                email = emailMatch,
                rawRecipientSummary = primary,
                confidence = confidence,
                source = source,
                sourceDescription = sourceDescription,
                lastVerifiedAt = timestamp,
                contextKey = contextKey
            )
            isPrimaryUsername -> RecipientContext(
                recipientType = RecipientType.USERNAME,
                username = primary,
                rawRecipientSummary = primary,
                confidence = confidence,
                source = source,
                sourceDescription = sourceDescription,
                lastVerifiedAt = timestamp,
                contextKey = contextKey
            )
            isGroupSubtitle -> RecipientContext(
                recipientType = RecipientType.GROUP_TITLE,
                displayName = primary,
                rawRecipientSummary = primary,
                confidence = confidence,
                source = source,
                sourceDescription = sourceDescription,
                lastVerifiedAt = timestamp,
                contextKey = contextKey
            )
            else -> RecipientContext(
                recipientType = if (secondaryUsername != null) RecipientType.USERNAME else RecipientType.DISPLAY_NAME,
                displayName = primary,
                username = secondaryUsername,
                rawRecipientSummary = if (secondaryUsername != null) "$primary ($secondaryUsername)" else primary,
                confidence = confidence,
                source = source,
                sourceDescription = sourceDescription,
                lastVerifiedAt = timestamp,
                contextKey = contextKey
            )
        }
    }

    /**
     * Extracts recipients from visible To / CC / BCC containers or chips on an email compose screen,
     * never touching Email Body or Subject text.
     */
    private fun extractEmailComposeRecipients(
        snapshot: WindowContextSnapshot,
        focusedNode: UiNodeSnapshot?
    ): RecipientContext {
        val nodeByIndex = snapshot.nodes.associateBy { it.nodeIndex }
        val extractedEmails = LinkedHashSet<String>()
        val extractedNames = LinkedHashSet<String>()

        // Find labeled To / CC / BCC container parent indices
        val recipientRowParents = HashSet<Int>()
        for (n in snapshot.nodes) {
            val id = n.viewIdResourceName?.lowercase()?.substringAfterLast('/').orEmpty()
            val textLower = (n.text ?: n.hintText ?: n.contentDescription ?: n.labeledByText)?.lowercase()?.trim().orEmpty()
            val isRowLabel = textLower in setOf("to", "to:", "cc", "cc:", "bcc", "bcc:") ||
                id in setOf("to", "to_content", "cc", "cc_content", "bcc", "bcc_content", "recipients")
            if (isRowLabel && n.parentIndex >= 0) {
                recipientRowParents.add(n.parentIndex)
            }
        }

        for (node in snapshot.nodes) {
            if (node.isPassword || node.isShowingHintText) continue

            val id = node.viewIdResourceName?.lowercase()?.substringAfterLast('/').orEmpty()
            val labelHint = (node.hintText ?: node.labeledByText ?: "").lowercase().trim()
            val isSubjectOrBody = id.contains("subject") || id.contains("body") ||
                labelHint.contains("subject") || labelHint.contains("compose email") || labelHint.contains("email body")
            if (isSubjectOrBody) continue

            // Never inspect the focused node's text if the focused node is body or subject
            if (focusedNode != null && node.nodeIndex == focusedNode.nodeIndex) {
                val fId = focusedNode.viewIdResourceName?.lowercase().orEmpty()
                val fHint = (focusedNode.hintText ?: focusedNode.labeledByText ?: "").lowercase()
                if (fId.contains("subject") || fId.contains("body") || fHint.contains("subject") || fHint.contains("compose")) {
                    continue
                }
            }

            val parentId = nodeByIndex[node.parentIndex]?.viewIdResourceName?.lowercase()?.substringAfterLast('/').orEmpty()
            val isRecipientNode = id.contains("recipient") || id.contains("chip") ||
                id in setOf("to", "to_content", "cc", "cc_content", "bcc", "bcc_content") ||
                parentId.contains("recipient") || parentId in setOf("to", "to_content", "cc", "cc_content", "bcc", "bcc_content") ||
                node.parentIndex in recipientRowParents

            if (!isRecipientNode) continue

            val raw = (node.text ?: node.contentDescription)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (isNoiseText(raw)) continue

            // Split comma/semicolon lists safely
            val parts = raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && !isNoiseText(it) }
            for (part in parts) {
                val email = EMAIL_REGEX.find(part)?.value
                if (email != null) {
                    extractedEmails.add(email)
                    val displayPart = part.substringBefore('<').replace(email, "").trim().trim('"')
                    if (displayPart.length >= 2 && !isNoiseText(displayPart)) {
                        extractedNames.add(displayPart)
                    }
                } else if (id.contains("chip") || parentId.contains("chip") || parentId.contains("recipient")) {
                    if (part.length in 2..60) {
                        extractedNames.add(part)
                    }
                }
            }
        }

        val allEntries = if (extractedEmails.isNotEmpty()) extractedEmails.toList() else extractedNames.toList()
        if (allEntries.isEmpty()) return RecipientContext.UNKNOWN

        return if (allEntries.size > 1) {
            RecipientContext(
                recipientType = RecipientType.MULTIPLE_RECIPIENTS,
                displayName = extractedNames.firstOrNull() ?: allEntries.first(),
                email = extractedEmails.firstOrNull(),
                rawRecipientSummary = allEntries.take(3).joinToString(", ") + if (allEntries.size > 3) " +${allEntries.size - 3}" else "",
                confidence = RecipientConfidence.VERIFIED,
                source = RecipientSource.RECIPIENT_FIELD_VALUE,
                sourceDescription = "email_recipient_chips"
            )
        } else if (extractedEmails.isNotEmpty()) {
            val email = extractedEmails.first()
            RecipientContext(
                recipientType = RecipientType.EMAIL_ADDRESS,
                displayName = extractedNames.firstOrNull(),
                email = email,
                rawRecipientSummary = extractedNames.firstOrNull()?.let { "$it <$email>" } ?: email,
                confidence = RecipientConfidence.VERIFIED,
                source = RecipientSource.RECIPIENT_FIELD_VALUE,
                sourceDescription = "email_recipient_field"
            )
        } else {
            val name = extractedNames.first()
            RecipientContext(
                recipientType = RecipientType.DISPLAY_NAME,
                displayName = name,
                rawRecipientSummary = name,
                confidence = RecipientConfidence.HIGH,
                source = RecipientSource.RECIPIENT_FIELD_VALUE,
                sourceDescription = "email_recipient_chip"
            )
        }
    }
}
