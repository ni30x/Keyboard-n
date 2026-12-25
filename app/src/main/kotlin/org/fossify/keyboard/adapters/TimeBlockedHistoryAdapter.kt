package org.fossify.keyboard.adapters

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.keyboard.R
import org.fossify.keyboard.databinding.ItemTimeBlockAppGroupBinding
import org.fossify.keyboard.databinding.ItemTimeBlockHeaderBinding
import org.fossify.keyboard.databinding.ItemTimeBlockSessionBinding
import org.fossify.keyboard.helpers.InputContextDisplayHelper
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.SessionDeletionUiHelper
import org.fossify.keyboard.helpers.SessionDeletionUiState
import org.fossify.keyboard.models.SessionWithDeletions
import org.fossify.keyboard.models.TimeBlockedItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class TimeBlockedHistoryAdapter(
    private val onCorrectionRequested: ((sessionIds: List<Long>, currentPkg: String) -> Unit)? = null,
    private val onDeleteSessionRequested: ((session: org.fossify.keyboard.models.InputHistorySession) -> Unit)? = null,
    private val onRevealPasswordRequested: ((session: org.fossify.keyboard.models.InputHistorySession, currentlyRevealed: Boolean) -> Unit)? = null,
    private val onCopyPasswordRequested: ((session: org.fossify.keyboard.models.InputHistorySession) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_HEADER = 1
        private const val TYPE_APP_GROUP = 2
        private const val TYPE_SESSION = 3
    }

    private var rawSessions: List<SessionWithDeletions> = emptyList()
    private var newestFirst: Boolean = true
    private val displayItems = ArrayList<TimeBlockedItem>()
    private val expandedKeys = HashSet<String>()
    private val revealedSecrets = HashMap<String, String>()
    private val packageLabelCache = HashMap<String, String>()
    private val deletionUiState = SessionDeletionUiState()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private var highlightedDuplicateGroupId: String? = null

    fun setPasswordRevealed(vaultEntryId: String, plaintext: String?) {
        if (vaultEntryId.isEmpty()) return
        if (plaintext == null) {
            revealedSecrets.remove(vaultEntryId)
        } else {
            revealedSecrets[vaultEntryId] = plaintext
        }
        safeNotifyDataSetChanged()
    }

    fun clearRevealedSecret(vaultEntryId: String) {
        if (vaultEntryId.isNotEmpty() && revealedSecrets.remove(vaultEntryId) != null) {
            safeNotifyDataSetChanged()
        }
    }

    fun clearRevealedSecrets() {
        if (revealedSecrets.isNotEmpty()) {
            revealedSecrets.clear()
            safeNotifyDataSetChanged()
        }
    }

    fun setSessions(sessions: List<SessionWithDeletions>) {
        setSessions(sessions, newestFirst)
    }

    fun setSessions(sessions: List<SessionWithDeletions>, newestFirst: Boolean) {
        this.newestFirst = newestFirst
        rawSessions = sessions
        rebuildDisplayItems()
    }

    private fun SessionWithDeletions.activityTime(): Long {
        return maxOf(session.end_timestamp, session.start_timestamp)
    }

    internal fun getDisplayItemsForTest(): List<TimeBlockedItem> = displayItems.toList()

    internal fun setExpandedForTest(blockIndex: Int, appPackage: String, expanded: Boolean) {
        val key = "$blockIndex:$appPackage"
        if (expanded) {
            expandedKeys.add(key)
        } else {
            expandedKeys.remove(key)
        }
        rebuildDisplayItems()
    }

    private fun resolvePackageLabel(context: android.content.Context, packageName: String, fallbackLabel: String): String {
        packageLabelCache[packageName]?.let { return it }
        val resolved = try {
            val pm = context.packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            fallbackLabel
        }
        packageLabelCache[packageName] = resolved
        return resolved
    }

    private fun deduplicateByLifecycle(sessions: List<SessionWithDeletions>): List<SessionWithDeletions> {
        val byLifecycle = LinkedHashMap<String, SessionWithDeletions>()
        val result = ArrayList<SessionWithDeletions>(sessions.size)
        for (item in sessions) {
            val lid = item.session.lifecycle_id
            if (lid.isEmpty() || lid == "legacy") {
                result.add(item)
            } else {
                val existing = byLifecycle[lid]
                if (existing == null) {
                    byLifecycle[lid] = item
                } else {
                    val isDistinctTerminalPair =
                        existing.session.record_kind == InputHistoryRecordingEngine.RECORD_KIND_TERMINAL &&
                            item.session.record_kind == InputHistoryRecordingEngine.RECORD_KIND_TERMINAL &&
                            existing.session.final_text != item.session.final_text
                    val isRetryPair =
                        existing.session.status == InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED ||
                            item.session.status == InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED
                    if (isDistinctTerminalPair || isRetryPair) {
                        result.add(item)
                    } else {
                        val itemTime = item.activityTime()
                        val existingTime = existing.activityTime()
                        if (itemTime > existingTime || (itemTime == existingTime && item.session.id > existing.session.id)) {
                            byLifecycle[lid] = item
                        }
                    }
                }
            }
        }
        result.addAll(byLifecycle.values)
        return result
    }

    private fun rebuildDisplayItems() {
        displayItems.clear()
        if (rawSessions.isEmpty()) {
            safeNotifyDataSetChanged()
            return
        }

        val canonicalSessions = deduplicateByLifecycle(rawSessions)
        val cal = Calendar.getInstance()
        // Group by 2-hour block (0..11) using latest update/activity timestamp
        val sessionsByBlock = canonicalSessions.groupBy { sessionWithDeletions ->
            cal.timeInMillis = sessionWithDeletions.activityTime()
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            hour / 2
        }

        // Sort blocks by newest-first or oldest-first
        val sortedBlocks = if (newestFirst) {
            sessionsByBlock.keys.sortedDescending()
        } else {
            sessionsByBlock.keys.sorted()
        }

        for (blockIndex in sortedBlocks) {
            val blockSessions = sessionsByBlock[blockIndex] ?: continue
            val startHour = blockIndex * 2
            val endHour = startHour + 2
            val blockLabel = String.format("%02d:00 - %02d:00", startHour, endHour)

            // Group by COALESCE(effective_package_name, app_package) inside block
            val appGroups = blockSessions.groupBy { it.session.effective_package_name ?: it.session.app_package }

            displayItems.add(
                TimeBlockedItem.TimeBlockHeader(
                    blockIndex = blockIndex,
                    timeRangeLabel = blockLabel,
                    totalSessionsCount = blockSessions.size,
                    totalAppsCount = appGroups.size
                )
            )

            // Sort app groups by newest update time (when newestFirst) or oldest time
            val sortedPackages = if (newestFirst) {
                appGroups.entries
                    .sortedWith(
                        compareByDescending<Map.Entry<String, List<SessionWithDeletions>>> { entry ->
                            entry.value.maxOfOrNull { it.activityTime() } ?: 0L
                        }.thenBy { it.key }
                    )
                    .map { it.key }
            } else {
                appGroups.entries
                    .sortedWith(
                        compareBy<Map.Entry<String, List<SessionWithDeletions>>> { entry ->
                            entry.value.minOfOrNull { it.activityTime() } ?: Long.MAX_VALUE
                        }.thenBy { it.key }
                    )
                    .map { it.key }
            }

            for (pkg in sortedPackages) {
                val rawGroupSessions = appGroups[pkg] ?: continue
                val groupSessions = if (newestFirst) {
                    rawGroupSessions.sortedWith(
                        compareByDescending<SessionWithDeletions> { it.activityTime() }
                            .thenByDescending { it.session.id }
                    )
                } else {
                    rawGroupSessions.sortedWith(
                        compareBy<SessionWithDeletions> { it.activityTime() }
                            .thenBy { it.session.id }
                    )
                }
                val fallbackLabel = groupSessions.firstOrNull()?.session?.app_label ?: pkg
                val expandKey = "$blockIndex:$pkg"
                val isExpanded = expandedKeys.contains(expandKey)

                displayItems.add(
                    TimeBlockedItem.AppGroup(
                        blockIndex = blockIndex,
                        appPackage = pkg,
                        appLabel = fallbackLabel,
                        sessionCount = groupSessions.size,
                        isExpanded = isExpanded,
                        sessions = groupSessions
                    )
                )

                if (isExpanded) {
                    for (session in groupSessions) {
                        displayItems.add(
                            TimeBlockedItem.SessionEntry(
                                blockIndex = blockIndex,
                                appPackage = pkg,
                                sessionWithDeletions = session
                            )
                        )
                    }
                }
            }
        }
        safeNotifyDataSetChanged()
    }

    private fun safeNotifyDataSetChanged() {
        try {
            notifyDataSetChanged()
        } catch (_: Exception) {
            // Ignored when unattached in unit tests
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (displayItems[position]) {
            is TimeBlockedItem.TimeBlockHeader -> TYPE_HEADER
            is TimeBlockedItem.AppGroup -> TYPE_APP_GROUP
            is TimeBlockedItem.SessionEntry -> TYPE_SESSION
        }
    }

    override fun getItemCount(): Int = displayItems.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> {
                val binding = ItemTimeBlockHeaderBinding.inflate(inflater, parent, false)
                HeaderViewHolder(binding)
            }
            TYPE_APP_GROUP -> {
                val binding = ItemTimeBlockAppGroupBinding.inflate(inflater, parent, false)
                AppGroupViewHolder(binding)
            }
            else -> {
                val binding = ItemTimeBlockSessionBinding.inflate(inflater, parent, false)
                SessionViewHolder(binding)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = displayItems[position]) {
            is TimeBlockedItem.TimeBlockHeader -> (holder as HeaderViewHolder).bind(item)
            is TimeBlockedItem.AppGroup -> (holder as AppGroupViewHolder).bind(item)
            is TimeBlockedItem.SessionEntry -> (holder as SessionViewHolder).bind(item)
        }
    }

    inner class HeaderViewHolder(
        private val binding: ItemTimeBlockHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: TimeBlockedItem.TimeBlockHeader) {
            binding.blockTimeTitle.text = item.timeRangeLabel

            val sessionText = if (item.totalSessionsCount == 1) "1 session" else "${item.totalSessionsCount} sessions"
            val appText = if (item.totalAppsCount == 1) "1 app" else "${item.totalAppsCount} apps"
            binding.blockSessionsBadge.text = "$sessionText · $appText"
        }
    }

    inner class AppGroupViewHolder(
        private val binding: ItemTimeBlockAppGroupBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: TimeBlockedItem.AppGroup) {
            val context = binding.root.context
            val resolvedLabel = resolvePackageLabel(context, item.appPackage, item.appLabel)

            val isCorrected = item.sessions.any { it.session.corrected_at != null }
            val minConfidence = item.sessions.map { it.session.attribution_confidence }.minOrNull() ?: 1.0f

            when {
                isCorrected -> {
                    binding.appGroupLabel.text = resolvedLabel
                    binding.appGroupPackage.text = item.appPackage
                    binding.appGroupAttributionBadge.visibility = android.view.View.VISIBLE
                    binding.appGroupAttributionBadge.text = "corrected"
                    binding.appGroupAttributionBadge.background = GradientDrawable().apply {
                        cornerRadius = 16f
                        setColor(Color.parseColor("#150288D1"))
                        setStroke(1, Color.parseColor("#0288D1"))
                    }
                    binding.appGroupAttributionBadge.setTextColor(Color.parseColor("#0277BD"))

                    binding.appGroupChangeButton.visibility = android.view.View.VISIBLE
                    binding.appGroupChangeButton.text = "Change"
                }
                minConfidence < 0.5f -> {
                    val isSystemOrUnknown = item.appPackage == "com.android.systemui" || item.appPackage == "unknown"
                    binding.appGroupLabel.text = if (isSystemOrUnknown) "Unattributed" else resolvedLabel
                    binding.appGroupPackage.text = item.appPackage
                    binding.appGroupAttributionBadge.visibility = android.view.View.VISIBLE
                    binding.appGroupAttributionBadge.text = "unattributed"
                    binding.appGroupAttributionBadge.background = GradientDrawable().apply {
                        cornerRadius = 16f
                        setColor(Color.parseColor("#15FF9800"))
                        setStroke(1, Color.parseColor("#FF9800"))
                    }
                    binding.appGroupAttributionBadge.setTextColor(Color.parseColor("#E65100"))

                    binding.appGroupChangeButton.visibility = android.view.View.VISIBLE
                    binding.appGroupChangeButton.text = "Assign app"
                }
                minConfidence < 0.9f -> {
                    val suggestedPkg = item.sessions
                        .asSequence()
                        .mapNotNull { org.fossify.keyboard.helpers.AttributionResolver.extractSuggestedPackageFromEvidence(it.session.attribution_evidence) }
                        .firstOrNull()
                    val badgeLabel = if (!suggestedPkg.isNullOrEmpty() && suggestedPkg != item.appPackage) {
                        "likely ${resolvePackageLabel(context, suggestedPkg, suggestedPkg)}"
                    } else {
                        "host app"
                    }
                    binding.appGroupLabel.text = resolvedLabel
                    binding.appGroupPackage.text = item.appPackage
                    binding.appGroupAttributionBadge.visibility = android.view.View.VISIBLE
                    binding.appGroupAttributionBadge.text = badgeLabel
                    binding.appGroupAttributionBadge.background = GradientDrawable().apply {
                        cornerRadius = 16f
                        setColor(Color.parseColor("#1578909C"))
                        setStroke(1, Color.parseColor("#78909C"))
                    }
                    binding.appGroupAttributionBadge.setTextColor(Color.parseColor("#546E7A"))

                    binding.appGroupChangeButton.visibility = android.view.View.VISIBLE
                    binding.appGroupChangeButton.text = "Change"
                }
                else -> {
                    binding.appGroupLabel.text = resolvedLabel
                    binding.appGroupPackage.text = item.appPackage
                    binding.appGroupAttributionBadge.visibility = android.view.View.GONE
                    binding.appGroupChangeButton.visibility = android.view.View.GONE
                }
            }

            binding.appGroupChangeButton.setOnClickListener {
                val sessionIds = item.sessions.map { it.session.id }.filter { it != 0L }
                onCorrectionRequested?.invoke(sessionIds, item.appPackage)
            }

            val sessionText = if (item.sessionCount == 1) "1 session" else "${item.sessionCount} sessions"
            binding.appGroupCountBadge.text = sessionText

            val primaryColor = context.getProperPrimaryColor()

            val badgeDrawable = GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.parseColor("#15888888"))
                setStroke(1, Color.parseColor("#30888888"))
            }
            binding.appGroupCountBadge.background = badgeDrawable

            if (item.isExpanded) {
                binding.appGroupChevron.setImageResource(R.drawable.ic_chevron_up_vector)
                binding.appGroupCard.strokeColor = primaryColor
            } else {
                binding.appGroupChevron.setImageResource(R.drawable.ic_chevron_down_vector)
                binding.appGroupCard.setStrokeColor(Color.parseColor("#33888888"))
            }

            binding.appGroupCard.setOnClickListener {
                val expandKey = "${item.blockIndex}:${item.appPackage}"
                if (expandedKeys.contains(expandKey)) {
                    expandedKeys.remove(expandKey)
                } else {
                    expandedKeys.add(expandKey)
                }
                rebuildDisplayItems()
            }
        }
    }

    inner class SessionViewHolder(
        private val binding: ItemTimeBlockSessionBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: TimeBlockedItem.SessionEntry) {
            val sessionWithDeletions = item.sessionWithDeletions
            val session = sessionWithDeletions.session
            val deletions = sessionWithDeletions.deletions

            // Exact activity/update time (with edited indicator when updated significantly later)
            val activityTs = sessionWithDeletions.activityTime()
            val formattedTime = timeFormat.format(Date(activityTs))
            binding.sessionTime.text = if (session.end_timestamp - session.start_timestamp >= 60_000L) {
                "$formattedTime (edited)"
            } else {
                formattedTime
            }

            // Status badge styling supporting all statuses
            val (badgeText, badgeStrokeColor, badgeBgColor, badgeTextColor) = when (session.status) {
                InputHistoryRecordingEngine.STATUS_SENT, "0", "COMPLETED" -> {
                    StatusBadgeStyle("SENT", Color.parseColor("#4CAF50"), Color.parseColor("#224CAF50"), Color.parseColor("#388E3C"))
                }
                InputHistoryRecordingEngine.STATUS_LEFT_FIELD -> {
                    StatusBadgeStyle("LEFT FIELD (LIKELY SENT)", Color.parseColor("#0288D1"), Color.parseColor("#220288D1"), Color.parseColor("#0277BD"))
                }
                InputHistoryRecordingEngine.STATUS_DISCARDED, "1" -> {
                    StatusBadgeStyle("DISCARDED", Color.parseColor("#FF9800"), Color.parseColor("#22FF9800"), Color.parseColor("#F57C00"))
                }
                InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN -> {
                    StatusBadgeStyle("CLEARED (UNKNOWN)", Color.parseColor("#78909C"), Color.parseColor("#2278909C"), Color.parseColor("#546E7A"))
                }
                InputHistoryRecordingEngine.STATUS_RECOVERED -> {
                    StatusBadgeStyle("RECOVERED", Color.parseColor("#9C27B0"), Color.parseColor("#229C27B0"), Color.parseColor("#7B1FA2"))
                }
                InputHistoryRecordingEngine.STATUS_DRAFT -> {
                    StatusBadgeStyle("DRAFT", Color.parseColor("#FFB300"), Color.parseColor("#22FFB300"), Color.parseColor("#FF8F00"))
                }
                InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED -> {
                    StatusBadgeStyle("FAILED (SUSPECTED)", Color.parseColor("#F4511E"), Color.parseColor("#22F4511E"), Color.parseColor("#E64A19"))
                }
                InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY -> {
                    StatusBadgeStyle("SUBMITTED QUERY", Color.parseColor("#009688"), Color.parseColor("#22009688"), Color.parseColor("#00796B"))
                }
                InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED -> {
                    StatusBadgeStyle("RETRY (SUSPECTED)", Color.parseColor("#FFC107"), Color.parseColor("#22FFC107"), Color.parseColor("#FFA000"))
                }
                "ACTIVE", "PENDING_EMPTY" -> {
                    StatusBadgeStyle("OLD ENTRY", Color.parseColor("#9E9E9E"), Color.parseColor("#229E9E9E"), Color.parseColor("#616161"))
                }
                else -> {
                    val rawStatus = session.status ?: "UNKNOWN"
                    StatusBadgeStyle(rawStatus, Color.parseColor("#9E9E9E"), Color.parseColor("#229E9E9E"), Color.parseColor("#616161"))
                }
            }

            binding.sessionStatusBadge.text = badgeText
            val badgeDrawable = GradientDrawable().apply {
                cornerRadius = 20f
                setColor(badgeBgColor)
                setStroke(2, badgeStrokeColor)
            }
            binding.sessionStatusBadge.background = badgeDrawable
            binding.sessionStatusBadge.setTextColor(badgeTextColor)

            // Phase 5: Snapshot / Checkpoint indicator badge
            when (session.record_kind) {
                InputHistoryRecordingEngine.RECORD_KIND_SNAPSHOT -> {
                    binding.sessionSnapshotBadge.visibility = android.view.View.VISIBLE
                    binding.sessionSnapshotBadge.text = "SNAPSHOT"
                    binding.sessionSnapshotBadge.background = GradientDrawable().apply {
                        cornerRadius = 16f
                        setColor(Color.parseColor("#1578909C"))
                        setStroke(1, Color.parseColor("#78909C"))
                    }
                    binding.sessionSnapshotBadge.setTextColor(Color.parseColor("#546E7A"))
                }
                InputHistoryRecordingEngine.RECORD_KIND_CHECKPOINT -> {
                    binding.sessionSnapshotBadge.visibility = android.view.View.VISIBLE
                    binding.sessionSnapshotBadge.text = "CHECKPOINT"
                    binding.sessionSnapshotBadge.background = GradientDrawable().apply {
                        cornerRadius = 16f
                        setColor(Color.parseColor("#159C27B0"))
                        setStroke(1, Color.parseColor("#9C27B0"))
                    }
                    binding.sessionSnapshotBadge.setTextColor(Color.parseColor("#7B1FA2"))
                }
                else -> {
                    binding.sessionSnapshotBadge.visibility = android.view.View.GONE
                }
            }

            // Phase 6: Lifecycle indicator badge (↳ Lifecycle #... (retry of #...))
            val lifecycleId = session.lifecycle_id
            if (!lifecycleId.isNullOrEmpty() && lifecycleId != "legacy") {
                binding.sessionLifecycleBadge.visibility = android.view.View.VISIBLE
                val shortId = if (lifecycleId.length > 8) lifecycleId.take(8) else lifecycleId
                val label = if (session.retry_of != null) {
                    "↳ Lifecycle #$shortId (retry of #${session.retry_of})"
                } else {
                    "↳ Lifecycle #$shortId"
                }
                binding.sessionLifecycleBadge.text = label
            } else {
                binding.sessionLifecycleBadge.visibility = android.view.View.GONE
            }

            val contextSummary = InputContextDisplayHelper.formatSessionContext(binding.root.context, session)
            if (contextSummary != null) {
                binding.sessionContextSummary.visibility = android.view.View.VISIBLE
                binding.sessionContextSummary.text = contextSummary
            } else {
                binding.sessionContextSummary.visibility = android.view.View.GONE
                binding.sessionContextSummary.text = ""
            }

            // Phase 7: Suspected duplicate badge and group highlighting
            val duplicateGroupId = session.duplicate_group_id
            if (!duplicateGroupId.isNullOrEmpty()) {
                binding.sessionDuplicateBadge.visibility = android.view.View.VISIBLE
                binding.sessionDuplicateActionRow.visibility = android.view.View.VISIBLE
                binding.btnDeleteDuplicate.setOnClickListener {
                    onDeleteSessionRequested?.invoke(session)
                }
                val isHighlighted = (duplicateGroupId == highlightedDuplicateGroupId)
                binding.sessionDuplicateBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    if (isHighlighted) {
                        setColor(Color.parseColor("#339C27B0"))
                        setStroke(2, Color.parseColor("#9C27B0"))
                    } else {
                        setColor(Color.parseColor("#15FF9800"))
                        setStroke(1, Color.parseColor("#FF9800"))
                    }
                }
                binding.sessionDuplicateBadge.setTextColor(
                    if (isHighlighted) Color.parseColor("#7B1FA2") else Color.parseColor("#E65100")
                )

                if (isHighlighted) {
                    binding.root.setStrokeColor(Color.parseColor("#9C27B0"))
                    binding.root.strokeWidth = 4
                } else {
                    binding.root.setStrokeColor(Color.parseColor("#30888888"))
                    binding.root.strokeWidth = 1
                }

                binding.sessionDuplicateBadge.setOnClickListener {
                    highlightedDuplicateGroupId = if (highlightedDuplicateGroupId == duplicateGroupId) null else duplicateGroupId
                    safeNotifyDataSetChanged()
                }
            } else {
                binding.sessionDuplicateBadge.visibility = android.view.View.GONE
                binding.sessionDuplicateActionRow.visibility = android.view.View.GONE
                binding.root.setStrokeColor(Color.parseColor("#30888888"))
                binding.root.strokeWidth = 1
            }

            // Password Entry (BETA) masking and action controls
            val vaultId = session.vault_entry_id
            val isPasswordEntry = session.is_password_entry
            if (isPasswordEntry) {
                binding.sessionDeletionsCount.text = binding.root.context.getString(R.string.history_no_edits)
                binding.sessionDeletionsCount.alpha = 0.6f
                binding.sessionDeletionsCount.background = null
                binding.sessionDeletionsCount.setOnClickListener(null)
                binding.sessionDeletionsCount.isClickable = false
                binding.btnToggleShowDeleted.visibility = android.view.View.GONE
                binding.btnToggleShowDeleted.setOnClickListener(null)

                binding.sessionPasswordBadge.visibility = android.view.View.VISIBLE
                binding.sessionPasswordBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#1AE91E63"))
                    setStroke(1, Color.parseColor("#E91E63"))
                }
                binding.sessionPasswordBadge.setTextColor(Color.parseColor("#C2185B"))

                binding.sessionPasswordActionRow.visibility = android.view.View.VISIBLE
                val revealedText = if (!vaultId.isNullOrEmpty()) revealedSecrets[vaultId] else null
                val isRevealed = revealedText != null

                binding.btnToggleShowPassword.setText(if (isRevealed) R.string.hide_password else R.string.show_password)
                binding.btnToggleShowPassword.setIconResource(
                    if (isRevealed) R.drawable.ic_visibility_off_vector else R.drawable.ic_visibility_vector
                )
                binding.btnToggleShowPassword.setOnClickListener {
                    onRevealPasswordRequested?.invoke(session, isRevealed)
                }
                binding.btnCopyPassword.setOnClickListener {
                    onCopyPasswordRequested?.invoke(session)
                }

                binding.sessionContentText.alpha = 1.0f
                if (isRevealed) {
                    binding.sessionContentText.setTextIsSelectable(true)
                    binding.sessionContentText.text = revealedText
                    binding.sessionContentText.contentDescription = revealedText
                } else {
                    binding.sessionContentText.setTextIsSelectable(false)
                    binding.sessionContentText.text = org.fossify.keyboard.helpers.HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
                    binding.sessionContentText.contentDescription =
                        binding.root.context.getString(R.string.password_entry_badge)
                }
            } else {
                binding.sessionPasswordBadge.visibility = android.view.View.GONE
                binding.sessionPasswordActionRow.visibility = android.view.View.GONE

                SessionDeletionUiHelper.bindNonPasswordSession(
                    views = SessionDeletionUiHelper.Views(
                        deletionsCountView = binding.sessionDeletionsCount,
                        contentTextView = binding.sessionContentText,
                        toggleShowDeletedButton = binding.btnToggleShowDeleted
                    ),
                    session = session,
                    deletions = deletions,
                    uiState = deletionUiState,
                    onRequestRebind = {
                        val pos = bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) {
                            notifyItemChanged(pos)
                        }
                    }
                )
            }
        }
    }

    private data class StatusBadgeStyle(
        val text: String,
        val strokeColor: Int,
        val bgColor: Int,
        val textColor: Int
    )
}
