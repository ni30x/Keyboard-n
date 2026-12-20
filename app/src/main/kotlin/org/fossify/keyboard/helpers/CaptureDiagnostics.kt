package org.fossify.keyboard.helpers

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Separated capture context & privacy-safe diagnostics for Input History.
 * Never stores or logs raw private typed content.
 */
object CaptureDiagnostics {

    enum class CaptureSource {
        IME,
        ACCESSIBILITY,
        RECONCILER
    }

    enum class ReconciliationOutcome {
        EXACT_MATCH,
        RECONCILED_APPEND,
        RECONCILED_EDIT,
        DEFERRED_UNCERTAIN,
        FALLBACK_TO_IME,
        PRESERVED_PREVIOUS_STATE,
        RESET_AMBIGUOUS_DRIFT
    }

    enum class FailureCategory {
        NONE,
        MISSING_EVENT,
        UNAVAILABLE_TEXT_STATE,
        FIELD_NOT_EXPOSED,
        APP_TRANSITION,
        SESSION_TRANSITION,
        SENSITIVE_FIELD_EXCLUSION,
        RECONCILIATION_FAILURE,
        PERSISTENCE_FAILURE
    }

    enum class FieldClassification {
        UNKNOWN,
        MESSAGE_COMPOSER,
        DM_COMPOSER,
        EMAIL_BODY,
        EMAIL_SUBJECT,
        EMAIL_RECIPIENT_TO,
        EMAIL_RECIPIENT_CC,
        EMAIL_RECIPIENT_BCC,
        WEBSITE_SEARCH,
        SEARCH,
        URL,
        EMAIL,
        COMMENT_INPUT,
        MULTILINE_TEXT,
        SINGLE_LINE_TEXT,
        NUMBER
    }

    enum class FieldIdentityStatus {
        VERIFIED,
        PARTIAL,
        UNCERTAIN,
        UNAVAILABLE
    }

    enum class ContextDetectionSource {
        ACCESSIBILITY,
        IME,
        COMBINED,
        UNKNOWN
    }

    data class FieldContext(
        val packageName: String,
        val appLabel: String,
        val fieldLabel: String?,
        val fieldHint: String?,
        val fieldType: FieldClassification,
        val viewIdName: String?,
        val sessionId: String,
        val contextConfidence: Float,
        val inputType: Int = 0,
        val detectionSource: ContextDetectionSource = ContextDetectionSource.UNKNOWN,
        val lastConfirmedTimestamp: Long = System.currentTimeMillis(),
        val identityStatus: FieldIdentityStatus = FieldIdentityStatus.UNAVAILABLE,
        val fieldKey: String? = null
    )

    data class CaptureDiagnosticEvent(
        val source: CaptureSource,
        val eventType: String,
        val sessionId: String,
        val timestamp: Long,
        val contextTransition: String? = null,
        val reconciliationOutcome: ReconciliationOutcome? = null,
        val failureCategory: FailureCategory = FailureCategory.NONE,
        val captureConfidence: Float = 1.0f,
        val detail: String = ""
    )

    private const val MAX_EVENTS = 100
    private val eventsLock = Any()
    private val recentEvents = ArrayDeque<CaptureDiagnosticEvent>(MAX_EVENTS)

    fun record(event: CaptureDiagnosticEvent) {
        synchronized(eventsLock) {
            if (recentEvents.size >= MAX_EVENTS) {
                recentEvents.removeFirst()
            }
            recentEvents.addLast(event)
        }
    }

    fun snapshot(): List<CaptureDiagnosticEvent> = synchronized(eventsLock) {
        ArrayList(recentEvents)
    }

    fun clear() = synchronized(eventsLock) {
        recentEvents.clear()
    }

    fun classifyFromEditorInfo(attribute: EditorInfo?): Pair<FieldClassification, Float> {
        if (attribute == null) return FieldClassification.UNKNOWN to 0.2f
        return InputContextExtractor.classifyFromEditorInfo(attribute)
    }

    fun classifyFromAccessibilityMetadata(
        inputType: Int,
        isMultiLine: Boolean,
        hintText: String?,
        viewIdName: String?,
        packageName: String = "",
        className: String? = null,
        labelText: String? = null
    ): Pair<FieldClassification, Float> {
        return InputContextExtractor.classifyFromMetadata(
            packageName = packageName,
            inputType = inputType,
            imeOptions = 0,
            isMultiLine = isMultiLine,
            className = className,
            viewIdName = viewIdName,
            hintText = hintText,
            labelText = labelText
        )
    }
}
