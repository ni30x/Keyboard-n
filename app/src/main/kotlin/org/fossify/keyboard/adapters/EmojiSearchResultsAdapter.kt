package org.fossify.keyboard.adapters

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.emoji2.text.EmojiCompat
import androidx.recyclerview.widget.RecyclerView
import org.fossify.keyboard.databinding.ItemEmojiSearchResultBinding
import org.fossify.keyboard.helpers.EmojiData

class EmojiSearchResultsAdapter(
    private val context: Context,
    private val onClick: (EmojiData) -> Unit
) : RecyclerView.Adapter<EmojiSearchResultsAdapter.ViewHolder>() {

    var items: List<EmojiData> = emptyList()
        private set

    fun updateItems(newItems: List<EmojiData>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemEmojiSearchResultBinding.inflate(
            LayoutInflater.from(context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items.getOrNull(position) ?: return
        holder.bind(item)
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(
        private val binding: ItemEmojiSearchResultBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(emojiData: EmojiData) {
            binding.emojiValue.apply {
                text = try {
                    if (EmojiCompat.isConfigured() &&
                        EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED
                    ) {
                        EmojiCompat.get().process(emojiData.emoji)
                    } else {
                        emojiData.emoji
                    }
                } catch (_: Throwable) {
                    emojiData.emoji
                }
                setOnClickListener {
                    onClick(emojiData)
                }
            }
        }
    }
}
