package vn.qlpt.auth

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import vn.qlpt.config.AppConfig
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * [YC 1] Access Token = JWT ký HMAC-SHA256, sống 15 phút.
 * Chỉ chứa định danh tối thiểu (sub = user_id, role) – KHÔNG chứa CCCD, SĐT hay dữ liệu nhạy cảm
 * vì payload JWT chỉ được mã hóa Base64, ai cũng đọc được.
 */
object JwtService {
    private val algorithm = Algorithm.HMAC256(AppConfig.jwtSecret)

    val verifier: JWTVerifier = JWT.require(algorithm)
        .withIssuer(AppConfig.JWT_ISSUER)
        .withAudience(AppConfig.JWT_AUDIENCE)
        .withClaim("typ", "access")
        .acceptLeeway(5)
        .build()

    fun issueAccessToken(userId: Long, role: String): String = JWT.create()
        .withIssuer(AppConfig.JWT_ISSUER)
        .withAudience(AppConfig.JWT_AUDIENCE)
        .withSubject(userId.toString())
        .withClaim("role", role)
        .withClaim("typ", "access")
        .withJWTId(UUID.randomUUID().toString())
        .withIssuedAt(Instant.now())
        .withExpiresAt(Instant.now().plus(AppConfig.ACCESS_TOKEN_MINUTES, ChronoUnit.MINUTES))
        .sign(algorithm)
}
