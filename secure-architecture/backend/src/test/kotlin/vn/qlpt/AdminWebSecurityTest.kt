package vn.qlpt

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminWebSecurityTest {

    private fun backendDir(): File {
        val cwd = File(System.getProperty("user.dir")).canonicalFile
        return if (File(cwd, "deploy/nginx.conf").exists()) {
            cwd
        } else {
            File(cwd, "secure-architecture/backend").canonicalFile
        }
    }

    @Test
    fun `admin web SPA exists enforces CSP-clean DOM practices and avoids localStorage or XSS sinks`() {
        val webDir = File(backendDir().parentFile, "admin-web")
        val indexHtml = File(webDir, "index.html")
        val stylesCss = File(webDir, "styles.css")
        val appJs = File(webDir, "app.js")

        assertTrue(indexHtml.isFile && indexHtml.length() > 200, "Thiếu admin-web/index.html")
        assertTrue(stylesCss.isFile && stylesCss.length() > 200, "Thiếu admin-web/styles.css")
        assertTrue(appJs.isFile && appJs.length() > 500, "Thiếu admin-web/app.js")

        val html = indexHtml.readText(Charsets.UTF_8)
        assertTrue(html.contains("""href="./styles.css""""), "index.html phải nạp ./styles.css")
        assertTrue(html.contains("""<script type="module" src="./app.js"></script>"""), "index.html phải nạp ES module ./app.js")
        assertFalse(Regex("""\bon(click|submit|load|error|change)\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(html), "Cấm inline event handler vi phạm CSP")
        assertFalse(Regex("""\bstyle\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(html), "Cấm inline style vi phạm CSP")

        val js = appJs.readText(Charsets.UTF_8)
        assertTrue(js.contains("WEB_ADMIN"), "app.js phải gửi X-Client-Platform: WEB_ADMIN")
        assertFalse(js.contains("localStorage"), "Cấm lưu token dài hạn vào localStorage")
        assertFalse(js.contains("eval("), "Cấm dùng eval()")
        assertFalse(Regex("""\.innerHTML\s*=""").containsMatchIn(js), "Cấm gán innerHTML động để ngăn DOM XSS")

        for (requiredToken in listOf("/auth/login", "/auth/change-password", "/auth/refresh", "/auth/logout", "/admin/dashboard", "/admin/users", "/admin/audit-logs", "LANDLORD", "TENANT", "ADMIN")) {
            assertTrue(js.contains(requiredToken), "app.js thiếu thành phần bắt buộc: $requiredToken")
        }
    }

    @Test
    fun `nginx and docker-compose serve admin-web over TLS with strict Content-Security-Policy`() {
        val nginxFile = File(backendDir(), "deploy/nginx.conf")
        val composeFile = File(backendDir().parentFile.parentFile, "docker-compose.yml")

        assertTrue(nginxFile.isFile, "Thiếu deploy/nginx.conf")
        assertTrue(composeFile.isFile, "Thiếu docker-compose.yml")

        val nginx = nginxFile.readText(Charsets.UTF_8)
        assertTrue(nginx.contains("location /admin-web/"), "nginx.conf phải cấu hình location /admin-web/")
        assertTrue(nginx.contains("Content-Security-Policy"), "nginx.conf phải gắn header Content-Security-Policy")
        assertTrue(nginx.contains("script-src 'self'"), "CSP phải giới hạn script-src 'self'")
        assertTrue(nginx.contains("frame-ancestors 'none'"), "CSP phải chặn clickjacking frame-ancestors 'none'")
        assertTrue(nginx.contains("X-Frame-Options"), "nginx.conf phải gắn X-Frame-Options")

        val compose = composeFile.readText(Charsets.UTF_8)
        assertTrue(
            compose.contains("./secure-architecture/admin-web:/usr/share/nginx/html/admin-web:ro"),
            "docker-compose.yml phải mount read-only thư mục admin-web vào container nginx"
        )
    }
}
