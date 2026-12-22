package com.example.quanlyphongtro.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.ChatThread

class ChatThreadAdapter(
    private var threads: List<ChatThread>,
    private val onClick: (ChatThread) -> Unit
) : RecyclerView.Adapter<ChatThreadAdapter.ThreadVH>() {

    fun updateData(newList: List<ChatThread>) {
        threads = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThreadVH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_thread, parent, false)
        return ThreadVH(v)
    }

    override fun onBindViewHolder(holder: ThreadVH, position: Int) {
        val item = threads[position]
        holder.tvTitle.text = "${item.tenantName} • ${item.roomName}"
        holder.tvHouse.text = item.houseName
        holder.tvLastMsg.text = item.lastMessage.ifBlank { "Chưa có tin nhắn" }
        holder.tvTime.text = item.lastMessageAt
        if (item.unreadCount > 0) {
            holder.tvUnread.visibility = View.VISIBLE
            holder.tvUnread.text = item.unreadCount.toString()
        } else {
            holder.tvUnread.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = threads.size

    class ThreadVH(view: View) : RecyclerView.ViewHolder(view) {
        val tvTitle: TextView = view.findViewById(R.id.tvThreadTitle)
        val tvHouse: TextView = view.findViewById(R.id.tvThreadHouse)
        val tvLastMsg: TextView = view.findViewById(R.id.tvThreadLastMsg)
        val tvTime: TextView = view.findViewById(R.id.tvThreadTime)
        val tvUnread: TextView = view.findViewById(R.id.tvThreadUnread)
    }
}