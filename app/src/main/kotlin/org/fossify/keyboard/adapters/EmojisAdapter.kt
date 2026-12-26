package org.fossify.keyboard.adapters

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.emoji2.text.EmojiCompat
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.keyboard.R
import org.fossify.keyboard.databinding.ItemEmojiBinding
import org.fossify.keyboard.databinding.ItemEmojiCategoryTitleBinding
import org.fossify.keyboard.helpers.EmojiData
import org.fossify.keyboard.helpers.getCategoryTitleRes

class EmojisAdapter(
    val context: Context,
    var items: List<Item>,
    private val isDarkMode: Boolean = true,
    val itemClick: (emoji: EmojiData) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val layoutInflater = LayoutInflater.from(context)
    private val textColor = context.getProperTextColor()
    private val sectionHeadingColor = if (isDarkMode) {
        ContextCompat.getColor(context, R.color.emoji_section_heading)
    } else {
        textColor.adjustAlpha(0.6f)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            ITEM_TYPE_EMOJI -> EmojiViewHolder(
                ItemEmojiBinding.inflate(layoutInflater, parent, false)
            )

            ITEM_TYPE_CATEGORY -> EmojiCategoryViewHolder(
                ItemEmojiCategoryTitleBinding.inflate(layoutInflater, parent, false)
            )

            else -> throw IllegalArgumentException("Unsupported view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items.getOrNull(position) ?: return
        when (holder) {
            is EmojiViewHolder -> (item as? Item.Emoji)?.let { holder.bindView(it) }
            is EmojiCategoryViewHolder -> (item as? Item.Category)?.let { holder.bindView(it) }
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (items.getOrNull(position)) {
            is Item.Emoji -> ITEM_TYPE_EMOJI
            is Item.Category -> ITEM_TYPE_CATEGORY
            null -> ITEM_TYPE_EMOJI
        }
    }

    override fun getItemCount() = items.size

    @SuppressLint("NotifyDataSetChanged")
    fun updateItems(emojiItems: List<Item>) {
        items = emojiItems
        notifyDataSetChanged()
    }

    private fun safeProcessEmoji(rawEmoji: String): CharSequence {
        return try {
            if (EmojiCompat.isConfigured() && EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED) {
                EmojiCompat.get().process(rawEmoji) ?: rawEmoji
            } else {
                rawEmoji
            }
        } catch (_: IllegalStateException) {
            rawEmoji
        }
    }

    inner class EmojiViewHolder(val binding: ItemEmojiBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bindView(emoji: Item.Emoji) {
            val processed = safeProcessEmoji(emoji.emojiData.emoji)
            itemView.apply {
                binding.emojiValue.text = processed
                setOnClickListener {
                    itemClick.invoke(emoji.emojiData)
                }
            }
        }
    }

    inner class EmojiCategoryViewHolder(val binding: ItemEmojiCategoryTitleBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bindView(category: Item.Category) {
            binding.emojiCategoryTitle.apply {
                text = context.getString(getCategoryTitleRes(category.value))
                setTextColor(sectionHeadingColor)
            }
        }
    }

    sealed interface Item {
        data class Emoji(val emojiData: EmojiData) : Item
        data class Category(val value: String) : Item
    }

    companion object {
        private const val ITEM_TYPE_EMOJI = 0
        private const val ITEM_TYPE_CATEGORY = 1
    }
}
