package org.fossify.keyboard.helpers

import android.os.Build
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputBinding
import java.security.MessageDigest

/**
 * Resolves attribution and identity for an editor session.
 */
object AttributionResolver {

    const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    private val SYSTEM_HOST_PACKAGES = setOf(
        SYSTEM_UI_PACKAGE,
        "android",
        "com.android.settings",
        "com.google.android.webview",
        "com.android.webview"
    )

    data class Attribution(
        val userId: Int?,           // uid / 100000, null if unknown
        val packageName: String,
        val confidence: Float,      // 0f..1f
        val evidence: List<String>, // e.g. ["editor_package"], ["system_host", "recent_pkg:com.whatsapp"]
        val skip: Boolean = false,  // true if sensitive or should not create session
        val isPasswordField: Boolean = false,
        val editorPackage: String = packageName,
        val suggestedPackage: String? = null,
        val attributionSource: String = "unknown"
    )

    fun extractSuggestedPackageFromEvidence(evidence: String?): String? {
        if (evidence.isNullOrEmpty()) return null
        val marker = "recent_pkg:"
        val idx = evidence.indexOf(marker)
        if (idx < 0) return null
        val start = idx + marker.length
        val end = evidence.indexOfAny(charArrayOf('"', ',', ']', ' '), start).takeIf { it >= 0 } ?: evidence.length
        return evidence.substring(start, end).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Resolves attribution for an editor session based on:
     * - EditorInfo (packageName, inputType, hintText, fieldId)
     * - InputBinding (nullable, captured via onBindInput)
     * - RecentPackageRing
     * - Existing sensitive field detector
     */
    fun resolveAttribution(
        attribute: EditorInfo?,
        binding: InputBinding?,
        recentRing: RecentPackageRing,
        contextPackageName: String? = null,
        allowPasswordCapture: Boolean = false
    ): Attribution {
        val isPasswordField = PasswordCaptureService.isPasswordFieldOnly(attribute)
        val isNonPasswordSensitive = PasswordCaptureService.isNonPasswordSensitiveField(attribute)

        // Step 1: Non-password sensitive fields (OTP, 2FA, CVV, credit cards) are ALWAYS blocked.
        // Password fields are blocked unless allowPasswordCapture is explicitly true.
        if (attribute != null && (isNonPasswordSensitive ||
                    (!allowPasswordCapture && (isPasswordField ||
                        InputHistoryRecordingEngine.isPasswordInputType(attribute.inputType) ||
                        InputHistoryRecordingEngine.isSensitiveField(attribute))))
        ) {
            return Attribution(
                userId = null,
                packageName = attribute.packageName ?: "unknown",
                confidence = 0f,
                evidence = listOf("sensitive_field"),
                skip = true,
                isPasswordField = false,
                editorPackage = attribute.packageName ?: "unknown",
                suggestedPackage = null,
                attributionSource = "sensitive_field"
            )
        }

        // Step 2: Determine userId from InputBinding if available
        val evidenceList = mutableListOf<String>()
        var userId: Int? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && binding != null) {
            val uid = binding.uid
            if (uid >= 0) {
                userId = uid / 100000
            } else {
                evidenceList.add("single_instance_only")
            }
        } else {
            evidenceList.add("single_instance_only")
        }

        val rawPkg = attribute?.packageName?.trim() ?: ""
        val ownPkg = contextPackageName ?: ""

        // Step 3: Confidence ladder
        val isHost = rawPkg.isEmpty() || rawPkg in SYSTEM_HOST_PACKAGES || rawPkg == ownPkg

        if (!isHost) {
            // High confidence (>= 0.9f)
            evidenceList.add("editor_package")
            return Attribution(
                userId = userId,
                packageName = rawPkg,
                confidence = 0.95f,
                evidence = evidenceList,
                skip = false,
                isPasswordField = isPasswordField,
                editorPackage = rawPkg,
                suggestedPackage = null,
                attributionSource = "editor_package"
            )
        }

        // It is a known system host, own package, or empty
        val hostEvidence = if (rawPkg.isEmpty()) "unknown" else "system_host"
        evidenceList.add(hostEvidence)

        val excluded = HashSet<String>().apply {
            addAll(SYSTEM_HOST_PACKAGES)
            if (ownPkg.isNotEmpty()) add(ownPkg)
            add("unknown")
        }

        val recentOrigin = recentRing.mostRecent(excludePackages = excluded, withinMs = 60_000L)
        if (!recentOrigin.isNullOrEmpty()) {
            // Medium confidence (0.5f..0.9f): preserve honest editorPackage and expose recentOrigin as suggestedPackage
            evidenceList.add("recent_pkg:$recentOrigin")
            return Attribution(
                userId = userId,
                packageName = rawPkg.ifEmpty { SYSTEM_UI_PACKAGE },
                confidence = 0.7f,
                evidence = evidenceList,
                skip = false,
                isPasswordField = isPasswordField,
                editorPackage = rawPkg.ifEmpty { SYSTEM_UI_PACKAGE },
                suggestedPackage = recentOrigin,
                attributionSource = "recent_app_hint"
            )
        }

        // Low confidence (< 0.5f)
        return Attribution(
            userId = userId,
            packageName = rawPkg.ifEmpty { "unknown" },
            confidence = 0.3f,
            evidence = evidenceList,
            skip = false,
            isPasswordField = isPasswordField,
            editorPackage = rawPkg.ifEmpty { "unknown" },
            suggestedPackage = null,
            attributionSource = hostEvidence
        )
    }

    /**
     * Computes a stable 16-hex-character field fingerprint:
     * Combines inputType (int), hintText (toString), fieldId (int/toString),
     * and a stable hash of the package's own EditorInfo.fieldName if available.
     * Hashed with SHA-256; returns first 16 hex chars.
     *
     * Note: initialSelStart is intentionally NOT a primary component because
     * it changes on cursor movements.
     */
    fun fieldFingerprint(editorInfo: EditorInfo?): String {
        if (editorInfo == null) return "0000000000000000"

        val inputType = editorInfo.inputType
        val hintText = editorInfo.hintText?.toString() ?: ""
        val fieldId = editorInfo.fieldId
        val fieldName = editorInfo.fieldName ?: ""
        val imeOptions = editorInfo.imeOptions

        val combined = "$inputType|$fieldId|$fieldName|$hintText|$imeOptions"

        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(combined.toByteArray(Charsets.UTF_8))
            val hexString = StringBuilder()
            for (i in 0 until 8) { // 8 bytes = 16 hex chars
                val b = digest[i].toInt() and 0xFF
                if (b < 0x10) hexString.append('0')
                hexString.append(Integer.toHexString(b))
            }
            hexString.toString()
        } catch (e: Exception) {
            "legacy"
        }
    }
}
