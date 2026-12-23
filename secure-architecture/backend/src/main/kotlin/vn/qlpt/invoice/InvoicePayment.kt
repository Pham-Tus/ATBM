package vn.qlpt.invoice

import vn.qlpt.model.BankAccountDto
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.InvoicePaymentDto
import java.sql.Connection
import java.text.Normalizer

private const val VIETQR_GUID = "A000000727"
private const val VIETQR_TO_ACCOUNT = "QRIBFTTA"
private const val MAX_NOTE_LENGTH = 25 // giới hạn của trường nội dung chuyển khoản trong chuẩn EMVCo

/** Tài khoản nhận tiền phòng của chủ trọ; null khi chưa cấu hình. */
internal fun readBankAccount(c: Connection): BankAccountDto? =
    c.prepareStatement("SELECT bank_bin, bank_account_number, bank_account_name FROM settings WHERE id = 1").use { ps ->
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else BankAccountDto(rs.getString(1), rs.getString(2), rs.getString(3)).takeIf { it.accountNumber.isNotEmpty() }
        }
    }

/** Gắn thông tin chuyển khoản cho hóa đơn còn phải trả. Luôn dùng tài khoản hiện tại, không dùng tài khoản cũ. */
internal fun InvoiceDto.withPayment(bank: BankAccountDto?): InvoiceDto {
    if (bank == null || isPaid) return this
    val note = transferNote(id, monthYear, roomName)
    return copy(
        payment = InvoicePaymentDto(
            bankBin = bank.bankBin,
            accountNumber = bank.accountNumber,
            accountName = bank.accountName,
            transferNote = note,
            qrPayload = vietQrPayload(bank.bankBin, bank.accountNumber, totalAmount, note)
        )
    )
}

/** Nội dung chuyển khoản không dấu, VD "HD12 T122026 Phong 101"; mã hóa đơn đứng đầu nên không bị cắt mất. */
internal fun transferNote(invoiceId: Long, monthYear: String, roomName: String): String {
    val room = Normalizer.normalize(roomName, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace('đ', 'd').replace('Đ', 'D')
        .replace(Regex("[^A-Za-z0-9]+"), " ")
    return "HD$invoiceId T${monthYear.replace("/", "")} $room".take(MAX_NOTE_LENGTH).trim()
}

/** Chuỗi mã QR chuyển khoản theo chuẩn VietQR (NAPAS 247), app ngân hàng quét là điền sẵn số tiền và nội dung. */
internal fun vietQrPayload(bankBin: String, accountNumber: String, amount: Long, note: String): String {
    val beneficiary = tlv("00", bankBin) + tlv("01", accountNumber)
    val body = tlv("00", "01") +
        tlv("01", "12") + // mã dùng cho một khoản tiền cụ thể
        tlv("38", tlv("00", VIETQR_GUID) + tlv("01", beneficiary) + tlv("02", VIETQR_TO_ACCOUNT)) +
        tlv("53", "704") + // VND
        tlv("54", amount.toString()) +
        tlv("58", "VN") +
        tlv("62", tlv("08", note)) +
        "6304"
    return body + "%04X".format(crc16(body))
}

private fun tlv(id: String, value: String): String = id + value.length.toString().padStart(2, '0') + value

/** CRC-16/CCITT-FALSE theo EMVCo. */
internal fun crc16(text: String): Int {
    var crc = 0xFFFF
    for (byte in text.toByteArray(Charsets.US_ASCII)) {
        crc = crc xor (byte.toInt() shl 8)
        repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
        crc = crc and 0xFFFF
    }
    return crc
}
