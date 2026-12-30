package org.fossify.keyboard.adapters

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import org.fossify.keyboard.R
import org.fossify.keyboard.databinding.ItemHistoryAppGroupCardBinding
import org.fossify.keyboard.databinding.ItemHistoryCompactRowBinding
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.DeletionDisplayFormatter
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.SessionWithDeletions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryAppGroupCardAdapter(
    private val onSessionClicked: (sessionWithDeletions: SessionWithDeletions) -> Unit,
    private val onCorrectionRequested: ((sessionIds: List<Long>, currentPkg: String) -> Unit)? = null,
    private val onSessionLongPressed: ((sessionWithDeletions: SessionWithDeletions, anchorView: View) -> Unit)? = null,
    private val onSessionPreviewDismissed: (() -> Unit)? = null
) : RecyclerView.Adapter<HistoryAppGroupCardAdapter.GroupViewHolder>() {

    private val groups = ArrayList<HistoryAppGroupData>()
    private val expandedPackages = HashSet<String>()
    private val revealedSecrets = HashMap<String, String>()
    private val packageLabelCache = HashMap<String, String>()
    private val packageIconCache = HashMap<String, Drawable?>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun submitGroups(newGroups: List<HistoryAppGroupData>) {
        groups.clear()
        groups.addAll(newGroups)
        safeNotifyDataSetChanged()
    }

    fun setPasswordRevealed(vaultEntryId: String, plaintext: String?) {
        if (vaultEntryId.isEmpty()) return
        if (plaintext == null) {
            revealedSecrets.remove(vaultEntryId)
        } else {
            revealedSecrets[vaultEntryId] = plaintext
        }
        safeNotifyDataSetChanged()
    }

    fun getRevealedSecret(vaultEntryId: String?): String? {
        if (vaultEntryId.isNullOrEmpty()) return null
        return revealedSecrets[vaultEntryId]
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

    fun resolvePackageLabel(context: Context, packageName: String, fallbackLabel: String): String {
        packageLabelCache[packageName]?.let { return it }
        val resolved = try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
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

    fun resolvePackageIcon(context: Context, packageName: String): Drawable? {
        if (packageIconCache.containsKey(packageName)) {
            return packageIconCache[packageName]
        }
        val icon = try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: Exception) {
            null
        }
        packageIconCache[packageName] = icon
        return icon
    }

    private fun safeNotifyDataSetChanged() {
        try {
            notifyDataSetChanged()
        } catch (_: Exception) {
            // Safe when unattached in unit tests
        }
    }

    override fun getItemCount(): Int = groups.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val binding = ItemHistoryAppGroupCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return GroupViewHolder(binding)
    }

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        holder.bind(groups[position])
    }

    inner class GroupViewHolder(
        private val binding: ItemHistoryAppGroupCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(group: HistoryAppGroupData) {
            val ctx = binding.root.context
            val resolvedLabel = resolvePackageLabel(ctx, group.appPackage, group.fallbackLabel)
            val appIcon = resolvePackageIcon(ctx, group.appPackage)

            if (appIcon != null) {
                binding.appGroupIcon.imageTintList = null
                binding.appGroupIcon.setImageDrawable(appIcon)
            } else {
                binding.appGroupIcon.setImageResource(R.drawable.ic_apps_vector)
                binding.appGroupIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.history_text_primary))
            }

            val isCorrected = group.sessions.any { it.session.corrected_at != null }
            val minConfidence = group.sessions.minOfOrNull { it.session.attribution_confidence } ?: 1.0f

            when {
                isCorrected -> {
                    binding.appGroupTitle.text = resolvedLabel
                    binding.appGroupAttributionPill.visibility = View.VISIBLE
                    binding.appGroupAttributionPill.text = "corrected"
                    binding.appGroupAttributionPill.setTextColor(ContextCompat.getColor(ctx, R.color.history_accent_blue))
                    binding.appGroupAttributionPill.background = pillDrawable("#1E6FA3FF", "#6FA3FF")
                    binding.appGroupFixButton.visibility = View.VISIBLE
                    binding.appGroupFixButton.text = ctx.getString(R.string.change_app)
                }
                minConfidence < 0.5f -> {
                    val isSystemOrUnknown = group.appPackage == "com.android.systemui" || group.appPackage == "unknown"
                    binding.appGroupTitle.text = if (isSystemOrUnknown) "Unattributed" else resolvedLabel
                    binding.appGroupAttributionPill.visibility = View.VISIBLE
                    binding.appGroupAttributionPill.text = "unattributed"
                    binding.appGroupAttributionPill.setTextColor(ContextCompat.getColor(ctx, R.color.history_accent_orange))
                    binding.appGroupAttributionPill.background = pillDrawable("#22FB923C", "#FB923C")
                    binding.appGroupFixButton.visibility = View.VISIBLE
                    binding.appGroupFixButton.text = ctx.getString(R.string.assign_app)
                }
                minConfidence < 0.9f -> {
                    val suggestedPkg = group.sessions
                        .asSequence()
                        .mapNotNull { AttributionResolver.extractSuggestedPackageFromEvidence(it.session.attribution_evidence) }
                        .firstOrNull()
                    val badgeLabel = if (!suggestedPkg.isNullOrEmpty() && suggestedPkg != group.appPackage) {
                        "likely ${resolvePackageLabel(ctx, suggestedPkg, suggestedPkg)}"
                    } else {
                        "host app"
                    }
                    binding.appGroupTitle.text = resolvedLabel
                    binding.appGroupAttributionPill.visibility = View.VISIBLE
                    binding.appGroupAttributionPill.text = badgeLabel
                    binding.appGroupAttributionPill.setTextColor(ContextCompat.getColor(ctx, R.color.history_text_secondary))
                    binding.appGroupAttributionPill.background = pillDrawable("#20969CA8", "#737985")
                    binding.appGroupFixButton.visibility = View.VISIBLE
                    binding.appGroupFixButton.text = ctx.getString(R.string.change_app)
                }
                else -> {
                    binding.appGroupTitle.text = resolvedLabel
                    binding.appGroupAttributionPill.visibility = View.GONE
                    binding.appGroupFixButton.visibility = View.GONE
                }
            }

            binding.appGroupFixButton.setOnClickListener {
                val ids = group.sessions.map { it.session.id }.filter { it != 0L }
                onCorrectionRequested?.invoke(ids, group.appPackage)
            }

            val count = group.sessions.size
            binding.appGroupSubtitle.text = if (count == 1) "1 session" else "$count sessions"

            val isExpanded = expandedPackages.contains(group.appPackage)
            binding.appGroupChevron.setImageResource(
                if (isExpanded) R.drawable.ic_chevron_down_vector else R.drawable.ic_chevron_right_vector
            )
            binding.appGroupHeaderDivider.visibility = if (isExpanded && group.sessions.isNotEmpty()) {
                View.VISIBLE
            } else {
                View.GONE
            }
            binding.appGroupRowsContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE

            binding.appGroupHeader.setOnClickListener {
                if (expandedPackages.contains(group.appPackage)) {
                    expandedPackages.remove(group.appPackage)
                } else {
                    expandedPackages.add(group.appPackage)
                }
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                } else {
                    safeNotifyDataSetChanged()
                }
            }

            binding.appGroupRowsContainer.removeAllViews()
            if (!isExpanded) return

            val inflater = LayoutInflater.from(ctx)
            group.sessions.forEachIndexed { index, sessionWithDeletions ->
                val rowBinding = ItemHistoryCompactRowBinding.inflate(inflater, binding.appGroupRowsContainer, false)
                val session = sessionWithDeletions.session
                val activityTs = HistoryGroupingHelper.activityTime(sessionWithDeletions)
                rowBinding.compactRowTime.text = timeFormat.format(Date(activityTs))

                if (session.is_password_entry) {
                    val revealed = getRevealedSecret(session.vault_entry_id)
                    rowBinding.compactRowText.text = revealed ?: HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
                    rowBinding.compactRowText.setTextColor(ContextCompat.getColor(ctx, R.color.history_text_primary))
                    rowBinding.compactRowLockIcon.visibility = View.VISIBLE
                } else {
                    rowBinding.compactRowLockIcon.visibility = View.GONE
                    val formatted = DeletionDisplayFormatter.format(
                        session.final_text,
                        sessionWithDeletions.deletions
                    )
                    val previewText = when {
                        formatted.cleanText.isNotEmpty() -> formatted.cleanText.replace('\n', ' ')
                        sessionWithDeletions.deletions.isNotEmpty() -> ctx.getString(R.string.history_all_text_cleared)
                        else -> ctx.getString(R.string.history_empty_session)
                    }
                    rowBinding.compactRowText.text = previewText
                    rowBinding.compactRowText.setTextColor(
                        ContextCompat.getColor(
                            ctx,
                            if (formatted.cleanText.isNotEmpty()) R.color.history_text_primary else R.color.history_text_muted
                        )
                    )
                }

                val dotColorHex = when {
                    !session.duplicate_group_id.isNullOrEmpty() -> "#C084FC"
                    session.status == InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED -> "#F87171"
                    session.status == InputHistoryRecordingEngine.STATUS_DISCARDED || session.status == "1" -> "#FB923C"
                    session.status == InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN -> "#969CA8"
                    session.status == InputHistoryRecordingEngine.STATUS_RECOVERED -> "#C084FC"
                    session.status == InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY -> "#2DD4BF"
                    session.status == InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED -> "#FACC15"
                    else -> null
                }
                if (dotColorHex != null) {
                    rowBinding.compactRowStatusDot.visibility = View.VISIBLE
                    rowBinding.compactRowStatusDot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(dotColorHex))
                    }
                } else {
                    rowBinding.compactRowStatusDot.visibility = View.GONE
                }

                rowBinding.compactRowDivider.visibility = if (index < group.sessions.lastIndex) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

                rowBinding.compactRowRoot.setOnClickListener {
                    onSessionClicked(sessionWithDeletions)
                }

                if (onSessionLongPressed != null) {
                    var isPeekActive = false
                    rowBinding.compactRowRoot.setOnLongClickListener { view ->
                        isPeekActive = true
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        onSessionLongPressed.invoke(sessionWithDeletions, view)
                        true
                    }
                    rowBinding.compactRowRoot.setOnTouchListener { view, event ->
                        if (isPeekActive && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
                            isPeekActive = false
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            onSessionPreviewDismissed?.invoke()
                        }
                        false
                    }
                } else {
                    rowBinding.compactRowRoot.setOnLongClickListener(null)
                    rowBinding.compactRowRoot.setOnTouchListener(null)
                }

                binding.appGroupRowsContainer.addView(rowBinding.root)
            }
        }

        private fun pillDrawable(bgHex: String, strokeHex: String): GradientDrawable {
            return GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.parseColor(bgHex))
                setStroke(1, Color.parseColor(strokeHex))
            }
        }
    }
}
