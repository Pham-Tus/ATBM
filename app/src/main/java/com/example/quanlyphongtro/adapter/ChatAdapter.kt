package com.example.quanlyphongtro.adapter

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.ChatMessage

/** [showDate] là một phần của mục để dòng ngày được vẽ lại khi tải thêm tin cũ hơn phía trên. */
data class ChatItem(val message: ChatMessage, val showDate: Boolean) {
    companion object {
        fun from(messages: Collection<ChatMessage>): List<ChatItem> {
            var previousDate: String? = null
            return messages.map { m ->
                ChatItem(m, showDate = m.date != previousDate).also { previousDate = m.date }
            }
        }
    }
}

class ChatAdapter(private val viewerIsLandlord: Boolean) : ListAdapter<ChatItem, ChatAdapter.MessageViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder =
        MessageViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_chat_message, parent, false))

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) = holder.bind(getItem(position))

    inner class MessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvDate: TextView = itemView.findViewById(R.id.tvChatDate)
        private val bubble: LinearLayout = itemView.findViewById(R.id.layoutChatBubble)
        private val tvBody: TextView = itemView.findViewById(R.id.tvChatBody)
        private val tvTime: TextView = itemView.findViewById(R.id.tvChatTime)

        init {
            tvBody.maxWidth = (itemView.resources.displayMetrics.widthPixels * 0.72f).toInt()
        }

        fun bind(item: ChatItem) {
            val context = itemView.context
            val mine = item.message.fromLandlord == viewerIsLandlord
            tvDate.visibility = if (item.showDate) View.VISIBLE else View.GONE
            tvDate.text = item.message.date
            tvBody.text = item.message.body
            tvTime.text = item.message.time
            bubble.setBackgroundResource(if (mine) R.drawable.bg_chat_mine else R.drawable.bg_chat_theirs)
            bubble.layoutParams = (bubble.layoutParams as LinearLayout.LayoutParams).apply {
                gravity = if (mine) Gravity.END else Gravity.START
            }
            tvBody.setTextColor(ContextCompat.getColor(context, if (mine) R.color.white else R.color.text_primary))
            tvTime.setTextColor(ContextCompat.getColor(context, if (mine) R.color.primary_light else R.color.text_secondary))
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<ChatItem>() {
            override fun areItemsTheSame(oldItem: ChatItem, newItem: ChatItem) = oldItem.message.id == newItem.message.id
            override fun areContentsTheSame(oldItem: ChatItem, newItem: ChatItem) = oldItem == newItem
        }
    }
}
