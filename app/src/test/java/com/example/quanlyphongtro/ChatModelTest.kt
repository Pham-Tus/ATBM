package com.example.quanlyphongtro

import com.example.quanlyphongtro.adapter.ChatItem
import com.example.quanlyphongtro.model.ChatMessage
import com.example.quanlyphongtro.remote.ApiClient
import com.example.quanlyphongtro.remote.ChatPageDto
import com.example.quanlyphongtro.remote.toDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatModelTest {

    private fun message(id: Long, sentAt: String) = ChatMessage(id, fromLandlord = true, body = "x", sentAt = sentAt)

    @Test
    fun serverPageIsParsedWithVietnamDateAndTime() {
        val json = """{"messages":[{"id":7,"fromLandlord":false,"body":"Dạ","sentAt":"2026-12-23T06:05:09+07:00"}],"canSend":true,"tenantHasAccount":false}"""
        val page = ApiClient.gson.fromJson(json, ChatPageDto::class.java).toDomain()
        assertTrue(page.canSend)
        assertFalse(page.tenantHasAccount)
        assertEquals("23/12/2026", page.messages.single().date)
        assertEquals("06:05", page.messages.single().time)
    }

    @Test
    fun dateIsShownOnceForEachDay() {
        val items = ChatItem.from(
            listOf(
                message(1, "2026-12-22T23:59:00+07:00"),
                message(2, "2026-12-23T00:01:00+07:00"),
                message(3, "2026-12-23T08:00:00+07:00")
            )
        )
        assertEquals(listOf(true, true, false), items.map { it.showDate })
    }
}
