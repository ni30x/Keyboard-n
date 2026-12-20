package org.fossify.keyboard.helpers

import org.fossify.keyboard.helpers.CaptureDiagnostics.ContextDetectionSource
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldIdentityStatus

enum class RecipientType {
    DISPLAY_NAME,
    USERNAME,
    EMAIL_ADDRESS,
    GROUP_TITLE,
    MULTIPLE_RECIPIENTS,
    UNKNOWN
}

enum class RecipientConfidence {
    VERIFIED,
    HIGH,
    PARTIAL,
    UNCERTAIN,
    UNKNOWN
}

enum class RecipientSource {
    EXPLICIT_RECIPIENT_NODE,
    HEADER_TITLE,
    RECIPIENT_FIELD_VALUE,
    STRUCTURAL_CONTEXT,
    CACHED_VERIFIED,
    NONE
}

data class RecipientContext(
    val recipientType: RecipientType = RecipientType.UNKNOWN,
    val displayName: String? = null,
    val username: String? = null,
    val email: String? = null,
    val rawRecipientSummary: String? = null,
    val confidence: RecipientConfidence = RecipientConfidence.UNKNOWN,
    val source: RecipientSource = RecipientSource.NONE,
    val sourceDescription: String? = null,
    val lastVerifiedAt: Long = 0L,
    val contextKey: String? = null
) {
    val isKnown: Boolean
        get() = recipientType != RecipientType.UNKNOWN &&
            (!displayName.isNullOrBlank() || !username.isNullOrBlank() || !email.isNullOrBlank() || !rawRecipientSummary.isNullOrBlank())

    fun identitySignature(): String {
        if (!isKnown) return "UNKNOWN"
        return listOfNotNull(
            recipientType.name,
            displayName?.trim()?.lowercase(),
            username?.trim()?.lowercase(),
            email?.trim()?.lowercase(),
            rawRecipientSummary?.trim()?.lowercase()
        ).joinToString("|")
    }

    companion object {
        val UNKNOWN = RecipientContext()
    }
}

/**
 * Lightweight, immutable snapshot of an Accessibility node used for bounded context extraction
 * without retaining system AccessibilityNodeInfo references.
 */
data class UiNodeSnapshot(
    val nodeIndex: Int,
    val parentIndex: Int = -1,
    val depth: Int = 0,
    val packageName: String = "",
    val className: String? = null,
    val viewIdResourceName: String? = null,
    val text: String? = null,
    val hintText: String? = null,
    val contentDescription: String? = null,
    val paneTitle: String? = null,
    val labeledByText: String? = null,
    val inputType: Int = 0,
    val isEditable: Boolean = false,
    val isFocused: Boolean = false,
    val isPassword: Boolean = false,
    val isShowingHintText: Boolean = false,
    val isMultiLine: Boolean = false,
    val isClickable: Boolean = false,
    val isInsideScrollableList: Boolean = false,
    val topPx: Int = 0,
    val bottomPx: Int = 0
)

data class WindowContextSnapshot(
    val packageName: String,
    val windowId: Int = -1,
    val windowTitle: String? = null,
    val windowHeightPx: Int = 0,
    val focusedNodeIndex: Int = -1,
    val nodes: List<UiNodeSnapshot> = emptyList()
)

data class ImeFieldMetadata(
    val packageName: String = "",
    val inputType: Int = 0,
    val imeOptions: Int = 0,
    val fieldName: String? = null,
    val hintText: String? = null,
    val label: String? = null,
    val isMultiLine: Boolean = false
)

data class ExtractedContextResult(
    val fieldType: FieldClassification,
    val fieldLabel: String?,
    val fieldHint: String?,
    val viewIdName: String?,
    val inputType: Int,
    val fieldConfidence: Float,
    val identityStatus: FieldIdentityStatus,
    val detectionSource: ContextDetectionSource,
    val recipientContext: RecipientContext
)
