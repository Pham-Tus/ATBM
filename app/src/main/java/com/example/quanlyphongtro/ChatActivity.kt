package com.example.quanlyphongtro

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.ChatAdapter
import com.example.quanlyphongtro.adapter.ChatItem
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.ChatMessage
import com.example.quanlyphongtro.model.ChatPage
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.util.UiSecurity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.TreeMap

/**
 * Hộp chat giữa chủ trọ và một khách thuê, dùng chung cho cả hai phía.
 * Khi mở từ cổng khách thuê thì không truyền mã khách: máy chủ tự xác định hồ sơ từ tài khoản đăng nhập.
 * Tin nhắn không lưu vào cache ngoại tuyến.
 */
class ChatActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var adapter: ChatAdapter
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var tvNotice: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var layoutInput: View
    private lateinit var etMessage: EditText
    private lateinit var btnSend: ImageButton

    /** null khi người xem là khách thuê. */
    private var tenantId: Long? = null

    private val messages = TreeMap<Long, ChatMessage>()

    /**
     * Mã tin mới nhất nhận qua lần tải định kỳ. Không lấy từ tin vừa gửi, vì có thể có tin của phía bên kia
     * đến ngay trước đó mà chưa được tải về.
     */
    private var pollCursor: Long? = null
    private var readUpTo = 0L
    private var hasOlder = false
    private var loadingOlder = false
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiSecurity.protectScreen(this)
        repository = QlptRepository.getInstance(this)
        tenantId = intent.getLongExtra(EXTRA_TENANT_ID, 0L).takeIf { it > 0 }

        setContentView(R.layout.activity_chat)
        tvNotice = findViewById(R.id.tvChatNotice)
        tvEmpty = findViewById(R.id.tvChatEmpty)
        layoutInput = findViewById(R.id.layoutChatInput)
        etMessage = findViewById(R.id.etChatMessage)
        btnSend = findViewById(R.id.btnChatSend)
        findViewById<TextView>(R.id.tvChatTitle).text = intent.getStringExtra(EXTRA_TITLE) ?: "Chủ trọ"
        findViewById<View>(R.id.btnChatBack).setOnClickListener { finish() }
        btnSend.setOnClickListener { send() }

        // Android 15+ vẽ tràn viền: chừa chỗ cho thanh trạng thái, thanh điều hướng và bàn phím
        val header = findViewById<View>(R.id.chatHeader)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.chatRoot)) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            header.updatePadding(top = bars.top)
            root.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        adapter = ChatAdapter(viewerIsLandlord = tenantId != null)
        layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        findViewById<RecyclerView>(R.id.rvChat).also { list ->
            list.layoutManager = layoutManager
            list.adapter = adapter
            list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy < 0 && layoutManager.findFirstVisibleItemPosition() <= LOAD_OLDER_THRESHOLD) loadOlder()
                }
            })
            // Bàn phím mở ra làm danh sách thấp lại: giữ tin mới nhất trong tầm nhìn
            list.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top < oldBottom - oldTop) list.post { scrollToLatest() }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    pollOnce()
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
    }

    private suspend fun pollOnce() {
        val cursor = pollCursor
        when (val result = repository.getChat(tenantId, after = cursor)) {
            is AppResult.Success -> {
                val page = result.data
                if (cursor == null) hasOlder = page.messages.size >= QlptRepository.CHAT_PAGE_SIZE
                page.messages.lastOrNull()?.let { pollCursor = it.id }
                merge(page.messages)
                renderState(page)
                markRead()
            }
            is AppResult.Error -> showError(result)
        }
    }

    private fun renderState(page: ChatPage) {
        layoutInput.visibility = if (page.canSend) View.VISIBLE else View.GONE
        tvEmpty.text = "Chưa có tin nhắn nào."
        tvEmpty.visibility = if (messages.isEmpty()) View.VISIBLE else View.GONE
        showNotice(
            when {
                !page.canSend -> "Khách đã trả phòng, chỉ xem lại được tin nhắn cũ."
                tenantId != null && !page.tenantHasAccount ->
                    "Khách chưa có tài khoản khớp hồ sơ (cùng phòng và số điện thoại) nên chưa đọc được tin nhắn."
                else -> null
            }
        )
    }

    private fun showNotice(text: String?) {
        tvNotice.text = text
        tvNotice.visibility = if (text != null) View.VISIBLE else View.GONE
    }

    private fun showError(error: AppResult.Error) {
        when {
            error.unauthorized || error.passwordChangeRequired -> backToLogin(error.message)
            error.code == "TENANT_PROFILE_REQUIRED" -> {
                layoutInput.visibility = View.GONE
                showNotice(null)
                messages.clear()
                adapter.submitList(emptyList())
                tvEmpty.text = error.message
                tvEmpty.visibility = View.VISIBLE
            }
            else -> {
                showNotice("${error.message} Đang thử lại...")
                if (pollCursor == null && messages.isEmpty()) tvEmpty.text = "Chưa tải được tin nhắn."
            }
        }
    }

    private fun backToLogin(message: String) {
        if (closing) return
        closing = true
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        lifecycleScope.launch {
            repository.logout()
            startActivity(
                Intent(this@ChatActivity, LoginActivity::class.java)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
            finish()
        }
    }

    private fun merge(newMessages: List<ChatMessage>, forceScroll: Boolean = false) {
        if (newMessages.isEmpty()) return
        val atBottom = layoutManager.findLastVisibleItemPosition() >= adapter.itemCount - 2
        val newestBefore = messages.keys.lastOrNull() ?: 0L
        newMessages.forEach { messages[it.id] = it }
        val hasNewer = messages.lastKey() > newestBefore
        adapter.submitList(ChatItem.from(messages.values)) {
            if (hasNewer && (atBottom || forceScroll)) scrollToLatest()
        }
    }

    private fun scrollToLatest() {
        if (adapter.itemCount > 0) layoutManager.scrollToPosition(adapter.itemCount - 1)
    }

    private suspend fun markRead() {
        val upTo = pollCursor ?: return
        if (upTo <= readUpTo) return
        if (repository.markChatRead(tenantId, upTo) is AppResult.Success) readUpTo = upTo
    }

    private fun loadOlder() {
        val oldest = messages.keys.firstOrNull() ?: return
        if (!hasOlder || loadingOlder) return
        loadingOlder = true
        lifecycleScope.launch {
            try {
                val result = repository.getChat(tenantId, before = oldest)
                if (result is AppResult.Success) {
                    hasOlder = result.data.messages.size >= QlptRepository.CHAT_PAGE_SIZE
                    merge(result.data.messages)
                }
            } finally {
                loadingOlder = false
            }
        }
    }

    private fun send() {
        val body = etMessage.text.toString().trim()
        if (body.isEmpty() || !btnSend.isEnabled) return
        btnSend.isEnabled = false
        lifecycleScope.launch {
            try {
                when (val result = repository.sendChat(tenantId, body)) {
                    is AppResult.Success -> {
                        if (etMessage.text.toString().trim() == body) etMessage.text.clear()
                        tvEmpty.visibility = View.GONE
                        merge(listOf(result.data), forceScroll = true)
                    }
                    is AppResult.Error -> {
                        // Giữ nguyên nội dung đang gõ để gửi lại
                        if (result.unauthorized || result.passwordChangeRequired) backToLogin(result.message)
                        else Toast.makeText(this@ChatActivity, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                btnSend.isEnabled = true
            }
        }
    }

    companion object {
        private const val EXTRA_TENANT_ID = "tenant_id"
        private const val EXTRA_TITLE = "title"
        private const val POLL_INTERVAL_MS = 4_000L
        private const val LOAD_OLDER_THRESHOLD = 5

        fun forLandlord(context: Context, tenant: Tenant): Intent = Intent(context, ChatActivity::class.java)
            .putExtra(EXTRA_TENANT_ID, tenant.id)
            .putExtra(EXTRA_TITLE, "${tenant.fullName} • ${tenant.roomName}")

        fun forTenant(context: Context): Intent = Intent(context, ChatActivity::class.java)
            .putExtra(EXTRA_TITLE, "Chủ trọ")
    }
}
