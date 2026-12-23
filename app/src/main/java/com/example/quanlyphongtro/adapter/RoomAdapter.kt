package com.example.quanlyphongtro.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.util.CurrencyUtils

/**
 * - Chủ trọ: thẻ gọn gồm tên phòng, tình trạng và tên khách; bấm vào để mở các mục của phòng.
 * - [readOnly]: danh sách phòng trống cho khách tìm phòng, hiện thêm giá, diện tích và tiện ích.
 */
class RoomAdapter(
    private var rooms: List<Room>,
    private val readOnly: Boolean = false,
    private val onClick: (Room) -> Unit = {}
) : RecyclerView.Adapter<RoomAdapter.RoomViewHolder>() {

    fun submitList(newList: List<Room>) {
        rooms = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RoomViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_room, parent, false)
        return RoomViewHolder(view)
    }

    override fun onBindViewHolder(holder: RoomViewHolder, position: Int) {
        holder.bind(rooms[position])
    }

    override fun getItemCount(): Int = rooms.size

    inner class RoomViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvRoomName: TextView = itemView.findViewById(R.id.tvRoomName)
        private val tvRoomStatus: TextView = itemView.findViewById(R.id.tvRoomStatus)
        private val tvRoomTenant: TextView = itemView.findViewById(R.id.tvRoomTenant)
        private val tvRoomDetails: TextView = itemView.findViewById(R.id.tvRoomDetails)

        fun bind(room: Room) {
            val context = itemView.context
            tvRoomName.text = room.name

            if (room.isOccupied) {
                tvRoomStatus.text = "Đã thuê"
                tvRoomStatus.setBackgroundResource(R.drawable.bg_badge_occupied)
                tvRoomStatus.setTextColor(ContextCompat.getColor(context, R.color.status_occupied_text))
                tvRoomTenant.text = room.tenantName ?: "Chưa có hồ sơ khách"
            } else {
                tvRoomStatus.text = "Chưa thuê"
                tvRoomStatus.setBackgroundResource(R.drawable.bg_badge_available)
                tvRoomStatus.setTextColor(ContextCompat.getColor(context, R.color.status_available_text))
                tvRoomTenant.text = if (readOnly) "Sẵn sàng đón khách vào ở" else "Chưa có khách"
            }

            if (readOnly) {
                tvRoomDetails.visibility = View.VISIBLE
                tvRoomDetails.text = buildString {
                    append("${CurrencyUtils.formatVnd(room.price)}/tháng • ${room.area} m²")
                    if (room.description.isNotBlank()) append("\nTiện ích: ${room.description}")
                }
            } else {
                tvRoomDetails.visibility = View.GONE
                itemView.setOnClickListener { onClick(room) }
            }
        }
    }
}
