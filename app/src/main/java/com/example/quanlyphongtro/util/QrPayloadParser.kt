package com.example.quanlyphongtro.util

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Phân tích mã QR mời vào phòng (`qlpt://join?v=1&code=<BASE64URL_CODE>`) hoặc mã mời nhập tay.
 * Không phụ thuộc `android.net.Uri` để chạy thuần trên cả JVM Unit Test lẫn Android Runtime.
 */
object QrPayloadParser {
    private val RAW_CODE_REGEX = Regex("^[A-Za-z0-9_-]{22,64}$")

    fun extractInviteCode(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 256) return null

        if (trimmed.startsWith("qlpt://join", ignoreCase = true)) {
            val query = trimmed.substringAfter('?', missingDelimiterValue = "")
            if (query.isBlank()) return null
            for (pair in query.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val key = pair.substring(0, idx).trim()
                if (key.equals("code", ignoreCase = true)) {
                    val value = runCatching {
                        URLDecoder.decode(pair.substring(idx + 1).trim(), StandardCharsets.UTF_8.name())
                    }.getOrNull()?.trim() ?: return null
                    return value.takeIf { RAW_CODE_REGEX.matches(it) }
                }
            }
            return null
        }

        return trimmed.takeIf { RAW_CODE_REGEX.matches(it) }
    }
}
