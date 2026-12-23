package com.example.quanlyphongtro.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.security.FieldCrypto
import com.example.quanlyphongtro.util.CurrencyUtils
import com.google.android.material.button.MaterialButton

class TenantAdapter(
    private var tenants: List<Tenant>,
    private val onCall: (Tenant) -> Unit,
    private val onEdit: (Tenant) -> Unit,
    private val onDelete: (Tenant) -> Unit
) : RecyclerView.Adapter<TenantAdapter.TenantViewHolder>() {

    fun submitList(newList: List<Tenant>) {
        tenants = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TenantViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_tenant, parent, false)
        return TenantViewHolder(view)
    }

    override fun onBindViewHolder(holder: TenantViewHolder, position: Int) {
        holder.bind(tenants[position])
    }

    override fun getItemCount(): Int = tenants.size

    inner class TenantViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tvTenantName)
        private val tvRoom: TextView = itemView.findViewById(R.id.tvTenantRoom)
        private val tvPhone: TextView = itemView.findViewById(R.id.tvTenantPhone)
        private val tvDetails: TextView = itemView.findViewById(R.id.tvTenantDetails)
        private val tvDeposit: TextView = itemView.findViewById(R.id.tvTenantDeposit)
        private val btnCall: MaterialButton = itemView.findViewById(R.id.btnTenantCall)
        private val btnEdit: MaterialButton = itemView.findViewById(R.id.btnTenantEdit)
        private val btnDelete: MaterialButton = itemView.findViewById(R.id.btnTenantDelete)

        fun bind(tenant: Tenant) {
            tvName.text = tenant.fullName
            tvRoom.text = tenant.roomName
            // [YC 2] Che số CCCD trên danh sách (chỉ hiện 4 số cuối); số đầy đủ chỉ xem trong form sửa
            val cccdText = if (tenant.idCard.isNotBlank()) "  •  CCCD: ${FieldCrypto.mask(tenant.idCard)}" else ""
            tvPhone.text = "SĐT: ${tenant.phone}$cccdText"

            val hometownText = if (tenant.hometown.isNotBlank()) tenant.hometown else "Chưa cập nhật"
            val dateText = if (tenant.startDate.isNotBlank()) tenant.startDate else "Chưa cập nhật"
            val endedText = tenant.endedDate?.let { "  •  Trả phòng: $it" }.orEmpty()
            val dueText = when {
                tenant.endedDate != null -> ""
                tenant.paymentDueDay != null -> "\nHạn đóng tiền: ngày ${tenant.paymentDueDay} hàng tháng"
                else -> "\nHạn đóng tiền: chưa thỏa thuận"
            }
            tvDetails.text = "Quê quán: $hometownText  •  Ngày vào: $dateText$endedText$dueText"
            tvDeposit.text = "Tiền cọc: ${CurrencyUtils.formatVnd(tenant.deposit)}"

            btnCall.setOnClickListener { onCall(tenant) }
            btnEdit.setOnClickListener { onEdit(tenant) }
            btnDelete.setOnClickListener { onDelete(tenant) }
            // Khách đã trả phòng: chỉ xem lại và gọi điện
            val isFormer = tenant.endedDate != null
            btnEdit.visibility = if (isFormer) View.GONE else View.VISIBLE
            btnDelete.visibility = if (isFormer) View.GONE else View.VISIBLE
            itemView.setOnClickListener(if (isFormer) null else View.OnClickListener { onEdit(tenant) })
        }
    }
}
