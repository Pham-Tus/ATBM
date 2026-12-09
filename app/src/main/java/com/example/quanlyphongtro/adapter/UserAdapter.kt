package com.example.quanlyphongtro.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.UserAccount
import com.google.android.material.button.MaterialButton

class UserAdapter(
    private var users: List<UserAccount>,
    private var currentUserId: Long,
    private val onResetPassword: (UserAccount) -> Unit,
    private val onToggleLock: (UserAccount) -> Unit,
    private val onEdit: (UserAccount) -> Unit,
    private val onDelete: (UserAccount) -> Unit
) : RecyclerView.Adapter<UserAdapter.UserViewHolder>() {

    fun updateCurrentUserId(userId: Long) {
        if (currentUserId != userId) {
            currentUserId = userId
            notifyDataSetChanged()
        }
    }

    fun submitList(newList: List<UserAccount>) {
        users = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): UserViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_user, parent, false)
        return UserViewHolder(view)
    }

    override fun onBindViewHolder(holder: UserViewHolder, position: Int) {
        holder.bind(users[position])
    }

    override fun getItemCount(): Int = users.size

    inner class UserViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.ivUserIcon)
        private val tvFullName: TextView = itemView.findViewById(R.id.tvUserFullName)
        private val tvAccountSub: TextView = itemView.findViewById(R.id.tvUserAccountSub)
        private val tvRoleBadge: TextView = itemView.findViewById(R.id.tvUserRoleBadge)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvUserMeta)
        private val btnResetPass: MaterialButton = itemView.findViewById(R.id.btnUserResetPass)
        private val btnToggleLock: MaterialButton = itemView.findViewById(R.id.btnUserToggleLock)
        private val btnEdit: MaterialButton = itemView.findViewById(R.id.btnUserEdit)
        private val btnDelete: MaterialButton = itemView.findViewById(R.id.btnUserDelete)

        fun bind(user: UserAccount) {
            val context = itemView.context
            val isSelf = user.id == currentUserId

            tvFullName.text = if (isSelf) "${user.fullName} (Bạn)" else user.fullName
            val phoneStr = if (user.phone.isNotBlank()) " • ${user.phone}" else ""
            tvAccountSub.text = "@${user.username}$phoneStr"

            if (!user.isActive) {
                tvRoleBadge.text = "ĐÃ KHÓA"
                tvRoleBadge.setBackgroundResource(R.drawable.bg_badge_unpaid)
                tvRoleBadge.setTextColor(ContextCompat.getColor(context, R.color.status_unpaid_text))
                ivIcon.setImageResource(R.drawable.ic_lock)
            } else if (user.isAdmin) {
                tvRoleBadge.text = "ADMIN"
                tvRoleBadge.setBackgroundResource(R.drawable.bg_badge_admin)
                tvRoleBadge.setTextColor(ContextCompat.getColor(context, R.color.status_admin_text))
                ivIcon.setImageResource(R.drawable.ic_admin)
            } else {
                tvRoleBadge.text = "KHÁCH THUÊ"
                tvRoleBadge.setBackgroundResource(R.drawable.bg_badge_available)
                tvRoleBadge.setTextColor(ContextCompat.getColor(context, R.color.status_available_text))
                ivIcon.setImageResource(R.drawable.ic_person)
            }

            val roomInfo = if (user.isAdmin) {
                "Quyền hạn: Toàn quyền quản trị hệ thống"
            } else {
                "Phòng liên kết: ${user.roomName ?: "Chưa gắn phòng"}"
            }
            val activeInfo = if (user.isActive) "Đang hoạt động" else "Tạm khóa"
            tvMeta.text = "$roomInfo • $activeInfo"

            btnToggleLock.text = if (user.isActive) "Khóa" else "Mở khóa"
            btnToggleLock.visibility = if (isSelf) View.GONE else View.VISIBLE
            btnDelete.visibility = if (isSelf) View.GONE else View.VISIBLE

            btnResetPass.setOnClickListener { onResetPassword(user) }
            btnToggleLock.setOnClickListener { onToggleLock(user) }
            btnEdit.setOnClickListener { onEdit(user) }
            btnDelete.setOnClickListener { onDelete(user) }
            itemView.setOnClickListener { onEdit(user) }
        }
    }
}
