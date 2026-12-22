package com.example.quanlyphongtro.adapter

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.ChatMessage
import com.google.android.material.card.MaterialCardView

class ChatMessageAdapter(
    private val currentUserId: Long,
    private val messages: MutableList<ChatMessage> = mutableListOf()
) : RecyclerView.Adapter<ChatMessageAdapter.MessageVH>() {

    fun setMessages(newList: List<ChatMessage>) {
        messages.clear()
        messages.addAll(newList)
        notifyDataSetChanged()
    }

    fun appendMessages(newItems: List<ChatMessage>) {
        if (newItems.isEmpty()) return
        val existingIds = messages.mapTo(HashSet()) { it.id }
        val toAdd = newItems.filter { it.id !in existingIds }
        if (toAdd.isEmpty()) return
        val start = messages.size
        messages.addAll(toAdd)
        notifyItemRangeInserted(start, toAdd.size)
    }

    fun lastMessageId(): Long = messages.lastOrNull()?.id ?: 0L

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageVH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_message, parent, false)
        return MessageVH(v)
    }

    override fun onBindViewHolder(holder: MessageVH, position: Int) {
        val msg = messages[position]
        val isMine = msg.senderId == currentUserId
        val ctx = holder.itemView.context
        val density = ctx.resources.displayMetrics.density
        val marginSide = (48 * density).toInt()

        holder.root.gravity = if (isMine) Gravity.END else Gravity.START
        val lp = holder.card.layoutParams as LinearLayout.LayoutParams
        if (isMine) {
            lp.marginStart = marginSide
            lp.marginEnd = 0
            holder.card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.primary))
            holder.card.strokeWidth = 0
            holder.tvContent.setTextColor(ContextCompat.getColor(ctx, R.color.white))
            holder.tvTime.setTextColor(0xFFDCEAFE.toInt())
        } else {
            lp.marginStart = 0
            lp.marginEnd = marginSide
            holder.card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.white))
            holder.card.strokeWidth = (1 * density).toInt()
            holder.tvContent.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            holder.tvTime.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
        }
        holder.card.layoutParams = lp
        holder.tvContent.text = msg.content
        holder.tvTime.text = msg.createdAt
    }

    override fun getItemCount(): Int = messages.size

    class MessageVH(view: View) : RecyclerView.ViewHolder(view) {
        val root: LinearLayout = view.findViewById(R.id.layoutChatBubbleRoot)
        val card: MaterialCardView = view.findViewById(R.id.cardChatBubble)
        val tvContent: TextView = view.findViewById(R.id.tvChatContent)
        val tvTime: TextView = view.findViewById(R.id.tvChatTime)
    }
}