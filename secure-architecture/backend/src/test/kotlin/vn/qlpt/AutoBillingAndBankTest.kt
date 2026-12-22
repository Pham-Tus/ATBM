package vn.qlpt

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.BoardingHouseDto
import vn.qlpt.model.GenerateDraftInvoicesResponse
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.TenantPortalDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoBillingAndBankTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.loginAndActivate(
        identifier: String,
        password: String = "123456"
    ): String {
        val res = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$password"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        val auth = json.decodeFromString(AuthResponse.serializer(), res.bodyAsText())
        if (auth.user.mustChangePassword) {
            val ch = client.post("/auth/change-password") {
                header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"oldPassword":"$password","newPassword":"NewPass123"}""")
            }
            assertEquals(HttpStatusCode.OK, ch.status)
        }
        return auth.accessToken
    }

    @Test
    fun `auto draft generation, single and batch publish, and bank transfer info work end-to-end`() = testApplication {
        TestDbSupport.configureApp(this)

        val landlordToken = loginAndActivate("chutro")
        val anToken = loginAndActivate("an")

        // 1. Update House A bank info and billingDay
        val houses = json.decodeFromString<List<BoardingHouseDto>>(
            client.get("/landlord/houses") {
                header(HttpHeaders.Authorization, "Bearer $landlordToken")
            }.bodyAsText()
        )
        val houseA = houses.first()
        val updateHouseRes = client.put("/landlord/houses/${houseA.id}") {
            header(HttpHeaders.Authorization, "Bearer $landlordToken")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "name":"${houseA.name}",
                    "address":"${houseA.address}",
                    "contactPhone":"${houseA.contactPhone}",
                    "electricRate":3500,
                    "waterRate":15000,
                    "serviceFee":100000,
                    "billingDay":5,
                    "autoGenerateInvoices":true,
                    "bankName":"MB Bank",
                    "bankAccountNumber":"0909888999",
                    "bankAccountName":"NGUYEN CHU TRO",
                    "bankBin":"970422"
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, updateHouseRes.status)
        val updatedHouse = json.decodeFromString(BoardingHouseDto.serializer(), updateHouseRes.bodyAsText())
        assertEquals(5, updatedHouse.billingDay)
        assertEquals("MB Bank", updatedHouse.bankName)

        // 2. Generate drafts for 12/2026 (3 occupied rooms across houses)
        val genRes1 = client.post("/landlord/invoices/generate-drafts") {
            header(HttpHeaders.Authorization, "Bearer $landlordToken")
            contentType(ContentType.Application.Json)
            setBody("""{"monthYear":"12/2026"}""")
        }
        assertEquals(HttpStatusCode.OK, genRes1.status)
        val gen1 = json.decodeFromString(GenerateDraftInvoicesResponse.serializer(), genRes1.bodyAsText())
        assertEquals(3, gen1.createdCount)
        assertEquals(0, gen1.skippedCount)
        assertTrue(gen1.drafts.all { it.status == "DRAFT" })

        // Idempotent second run -> 0 created, 3 skipped
        val genRes2 = client.post("/landlord/invoices/generate-drafts") {
            header(HttpHeaders.Authorization, "Bearer $landlordToken")
            contentType(ContentType.Application.Json)
            setBody("""{"monthYear":"12/2026"}""")
        }
        val gen2 = json.decodeFromString(GenerateDraftInvoicesResponse.serializer(), genRes2.bodyAsText())
        assertEquals(0, gen2.createdCount)
        assertEquals(3, gen2.skippedCount)

        // 3. Tenant portal hides DRAFT invoices and exposes bank info
        val portalBefore = json.decodeFromString(
            TenantPortalDto.serializer(),
            client.get("/me/portal") {
                header(HttpHeaders.Authorization, "Bearer $anToken")
            }.bodyAsText()
        )
        assertEquals("MB Bank", portalBefore.myHouse?.bankName)
        assertEquals("0909888999", portalBefore.myHouse?.bankAccountNumber)
        assertFalse(portalBefore.myInvoices.any { it.monthYear == "12/2026" })

        // 4. Cannot confirm manual payment on DRAFT invoice
        val draftAn = gen1.drafts.first { it.roomName == "Phòng 101" }
        val payDraftRes = client.post("/landlord/invoices/${draftAn.id}/manual-payment") {
            header(HttpHeaders.Authorization, "Bearer $landlordToken")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Thu tien mat"}""")
        }
        assertEquals(HttpStatusCode.Conflict, payDraftRes.status)

        // 5. Publish single invoice (Way 1: small landlord)
        val publishSingleRes = client.post("/landlord/invoices/${draftAn.id}/publish") {
            header(HttpHeaders.Authorization, "Bearer $landlordToken")
            contentType(ContentType.Application.Json)
            setBody("""{"newElectric":${draftAn.oldElectric + 50},"newWater":${draftAn.oldWater + 5}}""")
        }
        assertEquals(HttpStatusCode.OK, publishSingleRes.status)
        val publishedAn = json.decodeFromString(InvoiceDto.serializer(), publishSingleRes.bodyAsText())
        assertEquals("PUBLISHED", publishedAn.status)
        assertEquals(50 * 3500L, publishedAn.electricCost)
        assertEquals(5 * 15000L, publishedAn.waterCost)

        // 6. Batch publish remaining 2 drafts (Way 2: batch meter reading)
        val remaining = gen1.drafts.filter { it.id != draftAn.id }
        val batchItemsJson = remaining.joinToString(",") {
            """{"invoiceId":${it.id},"newElectric":${it.oldElectric + 20},"newWater":${it.oldWater + 2}}"""
        }
        val batchRes = client.post("/landlord/invoices/batch-publish") {
            header(HttpHeaders.Authorization, "Bearer $landlordToken")
            contentType(ContentType.Application.Json)
            setBody("""{"items":[$batchItemsJson]}""")
        }
        assertEquals(HttpStatusCode.OK, batchRes.status)
        val batchPublished = json.decodeFromString<List<InvoiceDto>>(batchRes.bodyAsText())
        assertEquals(2, batchPublished.size)
        assertTrue(batchPublished.all { it.status == "PUBLISHED" })

        // 7. Tenant portal now shows 12/2026 invoice
        val portalAfter = json.decodeFromString(
            TenantPortalDto.serializer(),
            client.get("/me/portal") {
                header(HttpHeaders.Authorization, "Bearer $anToken")
            }.bodyAsText()
        )
        assertTrue(portalAfter.myInvoices.any { it.monthYear == "12/2026" && it.status == "PUBLISHED" })
    }
}
