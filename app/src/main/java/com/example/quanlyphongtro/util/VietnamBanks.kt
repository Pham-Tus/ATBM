package com.example.quanlyphongtro.util

/** Ngân hàng nhận được chuyển khoản qua VietQR. Mã BIN lấy từ danh sách của vietqr.io (12/2026). */
object VietnamBanks {
    data class Bank(val bin: String, val name: String)

    val all: List<Bank> = listOf(
        "970425" to "ABBANK", "970416" to "ACB", "970405" to "Agribank", "970409" to "BacABank",
        "970438" to "BaoVietBank", "970454" to "BVBank (Bản Việt)", "970418" to "BIDV", "546034" to "CAKE by VPBank",
        "422589" to "CIMB", "970446" to "Co-opBank", "970431" to "Eximbank", "970437" to "HDBank",
        "970434" to "IndovinaBank", "668888" to "KBank", "970452" to "KienLongBank", "970449" to "LPBank",
        "970422" to "MB Bank", "970414" to "MBV", "970426" to "MSB", "970428" to "NamABank",
        "970419" to "NCB", "970448" to "OCB", "970430" to "PGBank", "970412" to "PVcomBank",
        "970403" to "Sacombank", "970400" to "SaigonBank", "970429" to "SCB", "970440" to "SeABank",
        "970443" to "SHB", "970424" to "Shinhan Bank", "970407" to "Techcombank", "963388" to "Timo",
        "970423" to "TPBank", "546035" to "Ubank by VPBank", "970444" to "VCBNeo (CBBank)", "970441" to "VIB",
        "970427" to "VietABank", "970433" to "VietBank", "970436" to "Vietcombank", "970415" to "VietinBank",
        "970432" to "VPBank", "970457" to "Woori Bank"
    ).map { (bin, name) -> Bank(bin, name) }

    fun nameOf(bin: String): String = all.firstOrNull { it.bin == bin }?.name ?: "Ngân hàng mã $bin"
}
