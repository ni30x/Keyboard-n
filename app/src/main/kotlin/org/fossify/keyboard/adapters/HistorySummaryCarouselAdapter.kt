package org.fossify.keyboard.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import org.fossify.keyboard.R
import org.fossify.keyboard.databinding.ItemHistorySummaryCardBinding
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.SessionWithDeletions
import java.util.Calendar
import java.util.Locale

sealed class HistorySummaryCard {
    abstract val title: String
    abstract val subtitle: String
    abstract val isSelected: Boolean

    data class DateCard(
        override val title: String,
        val totalSessions: Int,
        override val isSelected: Boolean
    ) : HistorySummaryCard() {
        override val subtitle: String = if (totalSessions == 1) "1 session" else "$totalSessions sessions"
    }

    data class TimeBlockCard(
        val blockIndex: Int,
        override val title: String,
        val sessionCount: Int,
        val appCount: Int,
        override val isSelected: Boolean
    ) : HistorySummaryCard() {
        override val subtitle: String
            get() {
                val sText = if (sessionCount == 1) "1 session" else "$sessionCount sessions"
                val aText = if (appCount == 1) "1 app" else "$appCount apps"
                return "$sText • $aText"
            }
    }
}

data class HistoryAppGroupData(
    val appPackage: String,
    val fallbackLabel: String,
    val sessions: List<SessionWithDeletions>
)

object HistoryGroupingHelper {

    fun activityTime(item: SessionWithDeletions): Long {
        return maxOf(item.session.end_timestamp, item.session.start_timestamp)
    }

    fun deduplicateByLifecycle(sessions: List<SessionWithDeletions>): List<SessionWithDeletions> {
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
                        val itemTime = activityTime(item)
                        val existingTime = activityTime(existing)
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

    fun groupByTwoHourBlocks(
        sessions: List<SessionWithDeletions>,
        newestFirst: Boolean
    ): Map<Int, List<SessionWithDeletions>> {
        val canonical = deduplicateByLifecycle(sessions)
        if (canonical.isEmpty()) return emptyMap()
        val cal = Calendar.getInstance()
        val grouped = canonical.groupBy { item ->
            cal.timeInMillis = activityTime(item)
            cal.get(Calendar.HOUR_OF_DAY) / 2
        }
        val sortedKeys = if (newestFirst) grouped.keys.sortedDescending() else grouped.keys.sorted()
        val ordered = LinkedHashMap<Int, List<SessionWithDeletions>>(sortedKeys.size)
        for (k in sortedKeys) {
            ordered[k] = grouped[k].orEmpty()
        }
        return ordered
    }

    fun buildSummaryCards(
        dateLabel: String,
        blocks: Map<Int, List<SessionWithDeletions>>,
        selectedBlockIndex: Int?
    ): List<HistorySummaryCard> {
        val totalSessions = blocks.values.sumOf { it.size }
        val cards = ArrayList<HistorySummaryCard>(blocks.size + 1)
        cards.add(
            HistorySummaryCard.DateCard(
                title = dateLabel,
                totalSessions = totalSessions,
                isSelected = selectedBlockIndex == null
            )
        )
        for ((blockIdx, blockSessions) in blocks) {
            val startHour = blockIdx * 2
            val endHour = startHour + 2
            val label = String.format(Locale.getDefault(), "%02d:00 – %02d:00", startHour, endHour)
            val appCount = blockSessions.map { it.session.effective_package_name ?: it.session.app_package }.toSet().size
            cards.add(
                HistorySummaryCard.TimeBlockCard(
                    blockIndex = blockIdx,
                    title = label,
                    sessionCount = blockSessions.size,
                    appCount = appCount,
                    isSelected = selectedBlockIndex == blockIdx
                )
            )
        }
        return cards
    }

    fun buildAppGroups(
        sessions: List<SessionWithDeletions>,
        newestFirst: Boolean
    ): List<HistoryAppGroupData> {
        if (sessions.isEmpty()) return emptyList()
        val grouped = sessions.groupBy { it.session.effective_package_name ?: it.session.app_package }
        val sortedPackages = if (newestFirst) {
            grouped.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, List<SessionWithDeletions>>> { entry ->
                        entry.value.maxOfOrNull { activityTime(it) } ?: 0L
                    }.thenBy { it.key }
                )
                .map { it.key }
        } else {
            grouped.entries
                .sortedWith(
                    compareBy<Map.Entry<String, List<SessionWithDeletions>>> { entry ->
                        entry.value.minOfOrNull { activityTime(it) } ?: Long.MAX_VALUE
                    }.thenBy { it.key }
                )
                .map { it.key }
        }
        return sortedPackages.map { pkg ->
            val rawGroup = grouped[pkg].orEmpty()
            val sortedSessions = if (newestFirst) {
                rawGroup.sortedWith(
                    compareByDescending<SessionWithDeletions> { activityTime(it) }
                        .thenByDescending { it.session.id }
                )
            } else {
                rawGroup.sortedWith(
                    compareBy<SessionWithDeletions> { activityTime(it) }
                        .thenBy { it.session.id }
                )
            }
            HistoryAppGroupData(
                appPackage = pkg,
                fallbackLabel = sortedSessions.firstOrNull()?.session?.app_label ?: pkg,
                sessions = sortedSessions
            )
        }
    }
}

class HistorySummaryCarouselAdapter(
    private val onDateCardClicked: () -> Unit,
    private val onTimeBlockCardClicked: (blockIndex: Int) -> Unit
) : RecyclerView.Adapter<HistorySummaryCarouselAdapter.CardViewHolder>() {

    private val items = ArrayList<HistorySummaryCard>()

    fun submitList(newItems: List<HistorySummaryCard>) {
        items.clear()
        items.addAll(newItems)
        try {
            notifyDataSetChanged()
        } catch (_: Exception) {
            // Safe when unattached in unit tests
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardViewHolder {
        val binding = ItemHistorySummaryCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CardViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CardViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class CardViewHolder(
        private val binding: ItemHistorySummaryCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(card: HistorySummaryCard) {
            val ctx = binding.root.context
            binding.summaryCardTitle.text = card.title
            binding.summaryCardSubtitle.text = card.subtitle

            when (card) {
                is HistorySummaryCard.DateCard -> {
                    val bgRes = if (card.isSelected) {
                        R.color.history_date_card_active
                    } else {
                        R.color.history_date_card_idle
                    }
                    val strokeRes = if (card.isSelected) {
                        R.color.history_date_card_active_border
                    } else {
                        R.color.history_date_card_idle_border
                    }
                    binding.summaryCardRoot.setCardBackgroundColor(ContextCompat.getColor(ctx, bgRes))
                    binding.summaryCardRoot.strokeColor = ContextCompat.getColor(ctx, strokeRes)
                    binding.summaryCardChevron.visibility = View.VISIBLE
                    binding.summaryCardRoot.setOnClickListener {
                        onDateCardClicked()
                    }
                }
                is HistorySummaryCard.TimeBlockCard -> {
                    val bgRes = if (card.isSelected) {
                        R.color.history_block_card_active
                    } else {
                        R.color.history_block_card_idle
                    }
                    val strokeRes = if (card.isSelected) {
                        R.color.history_block_card_active_border
                    } else {
                        R.color.history_block_card_idle_border
                    }
                    binding.summaryCardRoot.setCardBackgroundColor(ContextCompat.getColor(ctx, bgRes))
                    binding.summaryCardRoot.strokeColor = ContextCompat.getColor(ctx, strokeRes)
                    binding.summaryCardChevron.visibility = View.GONE
                    binding.summaryCardRoot.setOnClickListener {
                        onTimeBlockCardClicked(card.blockIndex)
                    }
                }
            }
        }
    }
}
