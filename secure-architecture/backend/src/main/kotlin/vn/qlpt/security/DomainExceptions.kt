package vn.qlpt.security

import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract

/** Lỗi kiểm tra đầu vào nghiệp vụ có chủ đích -> HTTP 400 Bad Request. */
class DomainValidationException(
    val code: String = "BAD_REQUEST",
    override val message: String? = null
) : RuntimeException(message ?: code)

/** Lỗi xung đột trạng thái nghiệp vụ có chủ đích -> HTTP 409 Conflict. */
class DomainConflictException(
    val code: String = "CONFLICT",
    override val message: String? = null
) : RuntimeException(message ?: code)

@OptIn(ExperimentalContracts::class)
inline fun requireDomain(
    condition: Boolean,
    code: String = "BAD_REQUEST",
    lazyMessage: () -> String
) {
    contract {
        returns() implies condition
    }
    if (!condition) {
        throw DomainValidationException(code = code, message = lazyMessage())
    }
}

@OptIn(ExperimentalContracts::class)
inline fun checkDomain(
    condition: Boolean,
    code: String = "CONFLICT",
    lazyMessage: () -> String
) {
    contract {
        returns() implies condition
    }
    if (!condition) {
        throw DomainConflictException(code = code, message = lazyMessage())
    }
}
