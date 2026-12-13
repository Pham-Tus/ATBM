package com.example.quanlyphongtro.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.util.CurrencyUtils
import com.google.android.material.button.MaterialButton

class RoomAdapter(
    private var rooms: List<Room>,
    private val readOnly: Boolean = false,
    private val onQrInvite: (Room) -> Unit = {},
    private val onPrimaryAction: (Room) -> Unit = {},
    private val onCheckout: (Room) -> Unit = {},
    private val onEdit: (Room) -> Unit = {},
    private val onDelete: (Room) -> Unit = {}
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
        private val tvHouseName: TextView = itemView.findViewById(R.id.tvRoomHouseName)
        private val tvRoomName: TextView = itemView.findViewById(R.id.tvRoomName)
        private val tvRoomStatus: TextView = itemView.findViewById(R.id.tvRoomStatus)
        private val tvRoomPrice: TextView = itemView.findViewById(R.id.tvRoomPrice)
        private val tvRoomArea: TextView = itemView.findViewById(R.id.tvRoomArea)
        private val tvRoomTenant: TextView = itemView.findViewById(R.id.tvRoomTenant)
        private val tvRoomDesc: TextView = itemView.findViewById(R.id.tvRoomDesc)
        private val layoutActions: LinearLayout = itemView.findViewById(R.id.layoutRoomActions)
        private val btnQr: MaterialButton = itemView.findViewById(R.id.btnRoomQr)
        private val btnPrimary: MaterialButton = itemView.findViewById(R.id.btnRoomActionPrimary)
        private val btnCheckout: MaterialButton = itemView.findViewById(R.id.btnRoomCheckout)
        private val btnEdit: MaterialButton = itemView.findViewById(R.id.btnRoomEdit)
        private val btnDelete: MaterialButton = itemView.findViewById(R.id.btnRoomDelete)

        fun bind(room: Room) {
            val context = itemView.context
            if (room.houseName.isNotBlank()) {
                tvHouseName.visibility = View.VISIBLE
                tvHouseName.text = room.houseName
            } else {
                tvHouseName.visibility = View.GONE
            }
            tvRoomName.text = room.name
            tvRoomPrice.text = "${CurrencyUtils.formatVnd(room.price)}/tháng"
            tvRoomArea.text = "• ${room.area} m²"

            if (room.isOccupied) {
                tvRoomStatus.text = "Đang thuê"
                tvRoomStatus.setBackgroundResource(R.drawable.bg_badge_occupied)
                tvRoomStatus.setTextColor(ContextCompat.getColor(context, R.color.status_occupied_text))
                tvRoomTenant.text = "Khách thuê: ${room.tenantName ?: "Đã có người ở"}"
                btnPrimary.text = "Lập hóa đơn"
                btnCheckout.visibility = View.VISIBLE
            } else {
                tvRoomStatus.text = "Phòng trống"
                tvRoomStatus.setBackgroundResource(R.drawable.bg_badge_available)
                tvRoomStatus.setTextColor(ContextCompat.getColor(context, R.color.status_available_text))
                tvRoomTenant.text = if (readOnly) "Trạng thái: Sẵn sàng đón khách vào ở" else "Khách thuê: Chưa có người thuê"
                btnPrimary.text = "+ Cho thuê"
                btnCheckout.visibility = View.GONE
            }

            if (room.description.isNotBlank()) {
                tvRoomDesc.visibility = View.VISIBLE
                tvRoomDesc.text = "Tiện ích: ${room.description}"
            } else {
                tvRoomDesc.visibility = View.GONE
            }

            if (readOnly) {
                layoutActions.visibility = View.GONE
                itemView.setOnClickListener(null)
            } else {
                layoutActions.visibility = View.VISIBLE
                btnQr.setOnClickListener { onQrInvite(room) }
                btnPrimary.setOnClickListener { onPrimaryAction(room) }
                btnCheckout.setOnClickListener { onCheckout(room) }
                btnEdit.setOnClickListener { onEdit(room) }
                btnDelete.setOnClickListener { onDelete(room) }
                itemView.setOnClickListener { onEdit(room) }
            }
        }
    }
}
