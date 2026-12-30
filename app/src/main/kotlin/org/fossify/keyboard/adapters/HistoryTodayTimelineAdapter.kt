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
import org.fossify.keyboard.databinding.ItemHistoryTimelineHeaderBinding
import org.fossify.keyboard.databinding.ItemHistoryTimelineRowBinding
import org.fossify.keyboard.helpers.DeletionDisplayFormatter
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.SessionWithDeletions
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

sealed class HistoryTimelineItem {
    data class HourHeader(
        val hour: Int,
        val rangeLabel: String,
        val count: Int
    ) : HistoryTimelineItem()

    data class Entry(
        val sessionWithDeletions: SessionWithDeletions,
        val isFirstInHour: Boolean,
        val isLastInHour: Boolean
    ) : HistoryTimelineItem()
}

object HistoryTimelineBuilder {
    fun buildItems(
        sessions: List<SessionWithDeletions>,
        newestFirst: Boolean
    ): List<HistoryTimelineItem> {
        if (sessions.isEmpty()) return emptyList()
        val sorted = if (newestFirst) {
            sessions.sortedWith(
                compareByDescending<SessionWithDeletions> { HistoryGroupingHelper.activityTime(it) }
                    .thenByDescending { it.session.id }
            )
        } else {
            sessions.sortedWith(
                compareBy<SessionWithDeletions> { HistoryGroupingHelper.activityTime(it) }
                    .thenBy { it.session.id }
            )
        }

        val cal = Calendar.getInstance()
        val groupedByHour = LinkedHashMap<Int, MutableList<SessionWithDeletions>>()
        for (item in sorted) {
            cal.timeInMillis = HistoryGroupingHelper.activityTime(item)
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            groupedByHour.getOrPut(hour) { ArrayList() }.add(item)
        }

        val result = ArrayList<HistoryTimelineItem>(sorted.size + groupedByHour.size)
        for ((hour, hourSessions) in groupedByHour) {
            val nextHour = (hour + 1) % 24
            val rangeLabel = if (hour == 23) {
                "23:00 – 24:00"
            } else {
                String.format(Locale.getDefault(), "%02d:00 – %02d:00", hour, nextHour)
            }
            result.add(
                HistoryTimelineItem.HourHeader(
                    hour = hour,
                    rangeLabel = rangeLabel,
                    count = hourSessions.size
                )
            )
            hourSessions.forEachIndexed { index, session ->
                result.add(
                    HistoryTimelineItem.Entry(
                        sessionWithDeletions = session,
                        isFirstInHour = index == 0,
                        isLastInHour = index == hourSessions.lastIndex
                    )
                )
            }
        }
        return result
    }
}

class HistoryTodayTimelineAdapter(
    private val onSessionClicked: (sessionWithDeletions: SessionWithDeletions) -> Unit,
    private val onSessionLongPressed: ((sessionWithDeletions: SessionWithDeletions, anchorView: View) -> Unit)? = null,
    private val onSessionPreviewDismissed: (() -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_ENTRY = 1
    }

    private val items = ArrayList<HistoryTimelineItem>()
    private val revealedSecrets = HashMap<String, String>()
    private val packageLabelCache = HashMap<String, String>()
    private val packageIconCache = HashMap<String, Drawable?>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun submitSessions(sessions: List<SessionWithDeletions>, newestFirst: Boolean) {
        items.clear()
        items.addAll(HistoryTimelineBuilder.buildItems(sessions, newestFirst))
        safeNotifyDataSetChanged()
    }

    fun getItemAt(position: Int): HistoryTimelineItem = items[position]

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

    private fun resolvePackageLabel(context: Context, packageName: String, fallbackLabel: String): String {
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

    private fun resolvePackageIcon(context: Context, packageName: String): Drawable? {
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

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is HistoryTimelineItem.HourHeader -> VIEW_TYPE_HEADER
            is HistoryTimelineItem.Entry -> VIEW_TYPE_ENTRY
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderViewHolder(ItemHistoryTimelineHeaderBinding.inflate(inflater, parent, false))
        } else {
            EntryViewHolder(ItemHistoryTimelineRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is HistoryTimelineItem.HourHeader -> (holder as HeaderViewHolder).bind(item)
            is HistoryTimelineItem.Entry -> (holder as EntryViewHolder).bind(item)
        }
    }

    inner class HeaderViewHolder(
        private val binding: ItemHistoryTimelineHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: HistoryTimelineItem.HourHeader) {
            val ctx = binding.root.context
            binding.timelineHeaderRange.text = item.rangeLabel
            binding.timelineHeaderCount.text = if (item.count == 1) {
                ctx.getString(R.string.timeline_single_entry)
            } else {
                ctx.getString(R.string.timeline_entries_count, item.count)
            }
        }
    }

    inner class EntryViewHolder(
        private val binding: ItemHistoryTimelineRowBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: HistoryTimelineItem.Entry) {
            val ctx = binding.root.context
            val swd = item.sessionWithDeletions
            val session = swd.session
            val activityTs = HistoryGroupingHelper.activityTime(swd)

            binding.timelineRowTime.text = timeFormat.format(Date(activityTs))
            binding.timelineRailTop.visibility = if (item.isFirstInHour) View.INVISIBLE else View.VISIBLE
            binding.timelineRailBottom.visibility = if (item.isLastInHour) View.INVISIBLE else View.VISIBLE

            if (session.is_password_entry) {
                val revealed = session.vault_entry_id?.let { revealedSecrets[it] }
                binding.timelineRowText.text = revealed ?: HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
                binding.timelineRowText.setTextColor(ContextCompat.getColor(ctx, R.color.history_text_primary))
                binding.timelineRowLockIcon.visibility = View.VISIBLE
            } else {
                binding.timelineRowLockIcon.visibility = View.GONE
                val formatted = DeletionDisplayFormatter.format(session.final_text, swd.deletions)
                val previewText = when {
                    formatted.cleanText.isNotEmpty() -> formatted.cleanText.replace('\n', ' ')
                    swd.deletions.isNotEmpty() -> ctx.getString(R.string.history_all_text_cleared)
                    else -> ctx.getString(R.string.history_empty_session)
                }
                binding.timelineRowText.text = previewText
                binding.timelineRowText.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (formatted.cleanText.isNotEmpty()) R.color.history_text_primary else R.color.history_text_muted
                    )
                )
            }

            val effectivePkg = session.effective_package_name ?: session.app_package
            val label = resolvePackageLabel(ctx, effectivePkg, session.app_label)
            val icon = resolvePackageIcon(ctx, effectivePkg)
            if (icon != null) {
                binding.timelineRowAppIcon.imageTintList = null
                binding.timelineRowAppIcon.setImageDrawable(icon)
            } else {
                binding.timelineRowAppIcon.setImageResource(R.drawable.ic_apps_vector)
                binding.timelineRowAppIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.history_text_secondary))
            }
            binding.timelineRowAppLabel.text = label

            val (badgeLabel, accentHex, bgHex) = when {
                !session.duplicate_group_id.isNullOrEmpty() -> Triple("DUP", "#C084FC", "#22C084FC")
                session.status == InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED -> Triple("FAILED", "#F87171", "#22F87171")
                session.status == InputHistoryRecordingEngine.STATUS_DISCARDED || session.status == "1" -> Triple("DISCARDED", "#FB923C", "#22FB923C")
                session.status == InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN -> Triple("UNCLEAR", "#969CA8", "#20969CA8")
                session.status == InputHistoryRecordingEngine.STATUS_RECOVERED -> Triple("RECOVERED", "#C084FC", "#22C084FC")
                session.status == InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY -> Triple("QUERY", "#2DD4BF", "#202DD4BF")
                session.status == InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED -> Triple("RETRY", "#FACC15", "#22FACC15")
                session.status == InputHistoryRecordingEngine.STATUS_DRAFT -> Triple("DRAFT", "#FACC15", "#22FACC15")
                session.status == InputHistoryRecordingEngine.STATUS_LEFT_FIELD -> Triple("LEFT", "#6FA3FF", "#1F6FA3FF")
                else -> Triple("SENT", "#4ADE80", "#1F4ADE80")
            }
            val accentColor = Color.parseColor(accentHex)
            binding.timelineNodeDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentColor)
            }
            binding.timelineRowStatusBadge.text = badgeLabel
            binding.timelineRowStatusBadge.setTextColor(accentColor)
            binding.timelineRowStatusBadge.background = GradientDrawable().apply {
                cornerRadius = 12f
                setColor(Color.parseColor(bgHex))
                setStroke(1, accentColor)
            }

            binding.timelineEntryCard.setOnClickListener {
                onSessionClicked(swd)
            }

            if (onSessionLongPressed != null) {
                var isPeekActive = false
                binding.timelineEntryCard.setOnLongClickListener { view ->
                    isPeekActive = true
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    onSessionLongPressed.invoke(swd, view)
                    true
                }
                binding.timelineEntryCard.setOnTouchListener { view, event ->
                    if (isPeekActive && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
                        isPeekActive = false
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        onSessionPreviewDismissed?.invoke()
                    }
                    false
                }
            } else {
                binding.timelineEntryCard.setOnLongClickListener(null)
                binding.timelineEntryCard.setOnTouchListener(null)
            }
        }
    }
}
