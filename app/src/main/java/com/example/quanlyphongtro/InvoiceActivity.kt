package com.example.quanlyphongtro

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.IssuedInvoice
import com.example.quanlyphongtro.reminder.InvoiceNotifier
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.QrCode
import com.example.quanlyphongtro.util.VietnamBanks
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Bảng hóa đơn tiền phòng kèm mã QR chuyển khoản. Chủ trọ xem trước rồi xuất cho khách; khách thuê xem hóa đơn đã xuất.
 *
 * Màn hình này không chặn chụp màn hình: khách cần ảnh mã QR để mở trong app ngân hàng trên cùng điện thoại,
 * và hóa đơn không chứa SĐT hay CCCD.
 */
class InvoiceActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var document: View
    private lateinit var btnIssue: MaterialButton
    private lateinit var btnBank: MaterialButton
    private lateinit var btnSave: MaterialButton
    private lateinit var btnShare: MaterialButton

    private var invoiceId = 0L
    private var isLandlord = false
    private var invoice: Invoice? = null
    private var openDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = QlptRepository.getInstance(this)
        val user = repository.sessionManager.getCachedUser()
        if (user == null || !repository.sessionManager.hasSession()) {
            finish()
            return
        }
        isLandlord = user.isAdmin
        invoiceId = intent.getLongExtra(EXTRA_INVOICE_ID, 0L)

        setContentView(R.layout.activity_invoice)
        document = findViewById(R.id.invoiceDocument)
        btnIssue = findViewById(R.id.btnInvoiceIssue)
        btnBank = findViewById(R.id.btnInvoiceBank)
        btnSave = findViewById(R.id.btnInvoiceSave)
        btnShare = findViewById(R.id.btnInvoiceShare)
        findViewById<View>(R.id.btnInvoiceBack).setOnClickListener { finish() }
        btnIssue.setOnClickListener { issue() }
        btnBank.setOnClickListener { BankAccountDialog.show(this, repository) { load() } }
        btnShare.setOnClickListener { share() }
        btnSave.setOnClickListener { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) save() }

        // Android 15+ vẽ tràn viền: chừa chỗ cho thanh trạng thái và thanh điều hướng
        val header = findViewById<View>(R.id.invoiceHeader)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.invoiceRoot)) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            header.updatePadding(top = bars.top)
            root.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        load()
    }

    override fun onDestroy() {
        openDialog?.dismiss()
        super.onDestroy()
    }

    private fun load() {
        lifecycleScope.launch {
            val result: AppResult<List<Invoice>> = if (isLandlord) {
                repository.getInvoices()
            } else {
                when (val portal = repository.getTenantPortal()) {
                    is AppResult.Success -> AppResult.Success(portal.data.myInvoices, portal.fromOfflineCache)
                    is AppResult.Error -> portal
                }
            }
            when (result) {
                is AppResult.Success -> {
                    val found = result.data.firstOrNull { it.id == invoiceId && (isLandlord || it.isIssued) }
                    if (found == null) closeWith("Hóa đơn này không còn xem được, có thể chủ trọ đang sửa lại") else render(found)
                }
                is AppResult.Error -> closeWith(result.message)
            }
        }
    }

    /** Hết phiên thì màn hình phía dưới tự chuyển về đăng nhập khi được mở lại. */
    private fun closeWith(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun render(invoice: Invoice) {
        this.invoice = invoice
        if (!isLandlord) InvoiceNotifier.markOpened(this, invoice)

        text(R.id.tvDocSubtitle, "${invoice.roomName} • Kỳ ${invoice.monthYear}")
        text(
            R.id.tvDocInfo,
            listOfNotNull(
                "Mã hóa đơn: HD${invoice.id}",
                "Khách thuê: ${invoice.tenantName}",
                "Ngày lập: ${invoice.createdDate}",
                invoice.dueDate?.let { "Hạn đóng: $it" }
            ).joinToString("\n")
        )

        findViewById<LinearLayout>(R.id.layoutDocRows).apply {
            removeAllViews()
            addRow("Tiền phòng", null, invoice.roomPrice)
            addRow("Tiền điện", usageDetail(invoice.oldElectric, invoice.newElectric, "kWh", invoice.electricRate, invoice.electricCost), invoice.electricCost)
            addRow("Tiền nước", usageDetail(invoice.oldWater, invoice.newWater, "m³", invoice.waterRate, invoice.waterCost), invoice.waterCost)
            addRow("Phí dịch vụ", "Wifi, rác, gửi xe", invoice.serviceFee)
        }
        text(R.id.tvDocTotal, CurrencyUtils.formatVnd(invoice.totalAmount))
        show(R.id.tvDocPaid, invoice.isPaid)

        val payment = invoice.payment
        show(R.id.layoutDocPayment, payment != null)
        if (payment != null) {
            findViewById<ImageView>(R.id.ivDocQr).setImageBitmap(QrCode.bitmap(payment.qrPayload, QR_SIZE_PX))
            text(
                R.id.tvDocBank,
                "Ngân hàng: ${VietnamBanks.nameOf(payment.bankBin)}\n" +
                    "Số tài khoản: ${payment.accountNumber}\n" +
                    "Chủ tài khoản: ${payment.accountName}\n" +
                    "Số tiền: ${CurrencyUtils.formatVnd(invoice.totalAmount)}\n" +
                    "Nội dung: ${payment.transferNote}"
            )
        }

        val status = when {
            !isLandlord && payment != null -> "Dùng app ngân hàng trên chính điện thoại này: bấm Lưu ảnh, rồi chọn ảnh đó ở mục quét mã QR."
            !isLandlord || invoice.isPaid -> null
            payment == null -> "Chưa có tài khoản ngân hàng nên chưa tạo được mã QR."
            invoice.isIssued -> "Đã gửi khách lúc ${invoice.issuedDisplay}."
            else -> "Đây là bản xem trước. Khách chỉ nhận được sau khi bạn bấm Xuất và gửi cho khách."
        }
        show(R.id.tvInvoiceNotice, status != null)
        text(R.id.tvInvoiceNotice, status.orEmpty())

        btnBank.visibility = visibleIf(isLandlord && !invoice.isPaid)
        btnBank.text = if (payment == null) "Nhập tài khoản ngân hàng" else "Đổi tài khoản nhận tiền"
        btnIssue.visibility = visibleIf(isLandlord && !invoice.isPaid && payment != null)
        btnIssue.text = if (invoice.isIssued) "Gửi lại cho khách" else "Xuất và gửi cho khách"

        val canExport = invoice.isIssued || invoice.isPaid
        btnShare.visibility = visibleIf(canExport)
        // Android 9 trở xuống cần quyền ghi bộ nhớ để lưu thẳng vào thư viện ảnh: dùng Chia sẻ thay thế
        btnSave.visibility = visibleIf(canExport && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        findViewById<View>(R.id.invoiceContent).visibility = View.VISIBLE
    }

    private fun usageDetail(old: Int, new: Int, unit: String, rate: Long, cost: Long): String {
        val usage = (new - old).coerceAtLeast(0)
        val price = if (usage * rate == cost) "$usage $unit × ${CurrencyUtils.formatVnd(rate)}" else "$usage $unit, giá theo bậc"
        return "Chỉ số $old → $new\n$price"
    }

    private fun LinearLayout.addRow(name: String, detail: String?, amount: Long) {
        val row = layoutInflater.inflate(R.layout.item_invoice_row, this, false)
        row.findViewById<TextView>(R.id.tvRowName).text = name
        row.findViewById<TextView>(R.id.tvRowDetail).apply {
            text = detail
            visibility = visibleIf(detail != null)
        }
        row.findViewById<TextView>(R.id.tvRowAmount).text = CurrencyUtils.formatVnd(amount)
        addView(row)
    }

    private fun issue() {
        btnIssue.isEnabled = false
        lifecycleScope.launch {
            when (val result = repository.issueInvoice(invoiceId)) {
                is AppResult.Success -> {
                    render(result.data.invoice)
                    showIssueResult(result.data)
                }
                is AppResult.Error ->
                    if (result.unauthorized || result.passwordChangeRequired) closeWith(result.message)
                    else Toast.makeText(this@InvoiceActivity, result.message, Toast.LENGTH_LONG).show()
            }
            btnIssue.isEnabled = true
        }
    }

    private fun showIssueResult(issued: IssuedInvoice) {
        openDialog = AlertDialog.Builder(this)
            .setTitle("Đã xuất hóa đơn")
            .setMessage(
                listOfNotNull(
                    issued.notified.takeIf { it.isNotEmpty() }
                        ?.let { "Đã gửi cho ${it.joinToString(", ")}. Điện thoại của khách thường báo trong khoảng 15 phút, hoặc ngay khi khách mở ứng dụng." },
                    issued.notNotified.takeIf { it.isNotEmpty() }
                        ?.let { "${it.joinToString(", ")} chưa có tài khoản khớp hồ sơ nên không nhận được trong ứng dụng. Bạn có thể bấm Chia sẻ để gửi ảnh hóa đơn qua Zalo hoặc tin nhắn." }
                ).joinToString("\n\n")
            )
            .setPositiveButton("Đóng", null)
            .show()
    }

    // ==================== XUẤT ẢNH ====================

    private fun drawDocument(): Bitmap =
        Bitmap.createBitmap(document.width, document.height, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawColor(Color.WHITE)
            document.draw(canvas)
        }

    private fun fileName(invoice: Invoice) = "HoaDon_HD${invoice.id}_${invoice.monthYear.replace("/", "-")}.png"

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun save() {
        val name = fileName(invoice ?: return)
        val bitmap = drawDocument()
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { writeToGallery(name, bitmap) }.isSuccess }
            Toast.makeText(
                this@InvoiceActivity,
                if (saved) "Đã lưu ảnh hóa đơn vào thư viện ảnh" else "Không lưu được ảnh, hãy thử lại",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun writeToGallery(name: String, bitmap: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/HoaDonPhongTro")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("insert")
        try {
            contentResolver.openOutputStream(uri).use { out ->
                if (out == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException("write")
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
    }

    private fun share() {
        val name = fileName(invoice ?: return)
        val bitmap = drawDocument()
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(cacheDir, EXPORT_DIR).apply { mkdirs() }
                    File(dir, name).also { f -> f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                }.getOrNull()
            }
            if (file == null) {
                Toast.makeText(this@InvoiceActivity, "Không tạo được ảnh, hãy thử lại", Toast.LENGTH_LONG).show()
                return@launch
            }
            val uri = FileProvider.getUriForFile(this@InvoiceActivity, "$packageName.files", file)
            val send = Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = android.content.ClipData.newRawUri(null, uri)
            startActivity(Intent.createChooser(send, "Gửi ảnh hóa đơn"))
        }
    }

    private fun text(id: Int, value: String) {
        findViewById<TextView>(id).text = value
    }

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = visibleIf(visible)
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    companion object {
        /** Thư mục trong cacheDir chứa ảnh hóa đơn đã chia sẻ; bị xóa khi đăng xuất. */
        const val EXPORT_DIR = "invoices"
        private const val EXTRA_INVOICE_ID = "invoice_id"
        private const val QR_SIZE_PX = 720

        fun intent(context: Context, invoiceId: Long): Intent =
            Intent(context, InvoiceActivity::class.java).putExtra(EXTRA_INVOICE_ID, invoiceId)
    }
}
