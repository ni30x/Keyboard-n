package org.fossify.keyboard.adapters

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.keyboard.databinding.ItemInputHistorySessionBinding
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.SessionDeletionUiHelper
import org.fossify.keyboard.helpers.SessionDeletionUiState
import org.fossify.keyboard.models.SessionWithDeletions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class InputHistoryAdapter(
    private var items: List<SessionWithDeletions> = emptyList()
) : RecyclerView.Adapter<InputHistoryAdapter.ViewHolder>() {

    private val dateFormat = SimpleDateFormat("MMM d, yyyy · HH:mm:ss", Locale.getDefault())
    private val deletionUiState = SessionDeletionUiState()

    fun updateItems(newItems: List<SessionWithDeletions>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemInputHistorySessionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(
        private val binding: ItemInputHistorySessionBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SessionWithDeletions) {
            val session = item.session
            val deletions = item.deletions

            // App Label & Package
            binding.sessionAppLabel.text = session.app_label
            binding.sessionAppPackage.text = session.app_package

            // Status Badge
            val isSent = session.status == InputHistoryRecordingEngine.STATUS_SENT
            binding.sessionStatusBadge.text = session.status

            val badgeStrokeColor = if (isSent) Color.parseColor("#4CAF50") else Color.parseColor("#FF9800")
            val badgeBgColor = if (isSent) Color.parseColor("#224CAF50") else Color.parseColor("#22FF9800")
            val badgeTextColor = if (isSent) Color.parseColor("#388E3C") else Color.parseColor("#F57C00")

            val badgeDrawable = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(badgeBgColor)
                setStroke(2, badgeStrokeColor)
            }
            binding.sessionStatusBadge.background = badgeDrawable
            binding.sessionStatusBadge.setTextColor(badgeTextColor)

            // Timestamp
            binding.sessionTimestamp.text = dateFormat.format(Date(session.start_timestamp))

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
