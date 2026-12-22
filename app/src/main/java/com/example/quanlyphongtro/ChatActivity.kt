package com.example.quanlyphongtro

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.ChatMessageAdapter
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ChatActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var adapter: ChatMessageAdapter

    private lateinit var rvMessages: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var etInput: EditText
    private lateinit var btnSend: MaterialButton

    private var threadId: Long = 0L
    private var pollingJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiSecurity.protectScreen(this)
        setContentView(R.layout.activity_chat)

        repository = QlptRepository.getInstance(this)
        val currentUserId = repository.sessionManager.getCachedUser()?.id ?: 0L

        threadId = intent.getLongExtra(EXTRA_THREAD_ID, 0L)
        if (threadId <= 0L) {
            finish()
            return
        }

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Tin nhắn" }
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()

        findViewById<TextView>(R.id.tvChatTitle).text = title
        findViewById<TextView>(R.id.tvChatSubtitle).text = subtitle
        findViewById<ImageButton>(R.id.btnChatBack).setOnClickListener { finish() }

        rvMessages = findViewById(R.id.rvChatMessages)
        tvEmpty = findViewById(R.id.tvChatEmpty)
        etInput = findViewById(R.id.etChatInput)
        btnSend = findViewById(R.id.btnChatSend)

        adapter = ChatMessageAdapter(currentUserId)
        val lm = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvMessages.layoutManager = lm
        rvMessages.adapter = adapter

        btnSend.setOnClickListener { sendMessage() }
    }

    override fun onResume() {
        super.onResume()
        startPolling()
    }

    override fun onPause() {
        pollingJob?.cancel()
        pollingJob = null
        super.onPause()
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            loadNewMessages(markRead = true)
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                loadNewMessages(markRead = true)
            }
        }
    }

    private suspend fun loadNewMessages(markRead: Boolean) {
        val afterId = adapter.lastMessageId()
        when (val res = repository.getChatMessages(threadId, afterId)) {
            is AppResult.Success -> {
                val items = res.data
                if (items.isNotEmpty()) {
                    adapter.appendMessages(items)
                    rvMessages.scrollToPosition(adapter.itemCount - 1)
                    if (markRead) {
                        repository.markChatThreadRead(threadId)
                    }
                }
                tvEmpty.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE
            }
            is AppResult.Error -> {
                if (res.unauthorized) {
                    finish()
                }
            }
        }
    }

    private fun sendMessage() {
        val text = etInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        btnSend.isEnabled = false
        lifecycleScope.launch {
            try {
                when (val res = repository.sendChatMessage(threadId, text)) {
                    is AppResult.Success -> {
                        etInput.setText("")
                        adapter.appendMessages(listOf(res.data))
                        tvEmpty.visibility = View.GONE
                        rvMessages.scrollToPosition(adapter.itemCount - 1)
                    }
                    is AppResult.Error -> {
                        Toast.makeText(this@ChatActivity, res.message, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                btnSend.isEnabled = true
            }
        }
    }

    companion object {
        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SUBTITLE = "extra_subtitle"
        private const val POLL_INTERVAL_MS = 4000L
    }
}