package com.koen.filecodebox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val client = FileCodeBoxClient()
    private val uiScope = CoroutineScope(Dispatchers.Main + Job())

    private lateinit var etServerUrl: EditText
    private lateinit var etAdminPassword: EditText
    private lateinit var etShareText: EditText
    private lateinit var etPickupCodeInput: EditText
    private lateinit var progressUpload: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var layoutResult: LinearLayout
    private lateinit var tvPickupCode: TextView
    private lateinit var tvFetchResult: TextView

    private var lastCode: String = ""

    private val pickFileLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) startUploadUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etServerUrl = findViewById(R.id.etServerUrl)
        etAdminPassword = findViewById(R.id.etAdminPassword)
        etShareText = findViewById(R.id.etShareText)
        etPickupCodeInput = findViewById(R.id.etPickupCodeInput)
        progressUpload = findViewById(R.id.progressUpload)
        tvStatus = findViewById(R.id.tvStatus)
        layoutResult = findViewById(R.id.layoutResult)
        tvPickupCode = findViewById(R.id.tvPickupCode)
        tvFetchResult = findViewById(R.id.tvFetchResult)

        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        val savedUrl = prefs.getString("server_url", "https://file.lamkc.dpdns.org") ?: "https://file.lamkc.dpdns.org"
        val savedPwd = prefs.getString("admin_pwd", "") ?: ""
        etServerUrl.setText(savedUrl)
        etAdminPassword.setText(savedPwd)

        findViewById<MaterialButton>(R.id.btnSaveServer).setOnClickListener {
            val u = currentServerUrl()
            val p = etAdminPassword.text.toString()
            prefs.edit()
                .putString("server_url", u)
                .putString("admin_pwd", p)
                .remove("auth_token")
                .apply()
            Toast.makeText(this, "服务器与密码已保存", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.btnPickFile).setOnClickListener {
            pickFileLauncher.launch("*/*")
        }

        findViewById<MaterialButton>(R.id.btnSendText).setOnClickListener {
            val txt = etShareText.text.toString()
            if (txt.isBlank()) {
                Toast.makeText(this, "请先输入要分享的文字", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startUploadText(txt)
        }

        findViewById<MaterialButton>(R.id.btnCopyCode).setOnClickListener {
            copyToClipboard("取件码", lastCode)
        }

        findViewById<MaterialButton>(R.id.btnCopyLink).setOnClickListener {
            val link = "${currentServerUrl()}/?code=$lastCode"
            copyToClipboard("取件链接", link)
        }

        findViewById<MaterialButton>(R.id.btnFetch).setOnClickListener {
            val code = etPickupCodeInput.text.toString().trim()
            if (code.isEmpty()) {
                Toast.makeText(this, "请输入取件码", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startFetch(code)
        }

        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (streamUri != null) {
            startUploadUri(streamUri)
            return
        }
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!sharedText.isNullOrBlank()) {
            etShareText.setText(sharedText)
            startUploadText(sharedText)
        }
    }

    private fun ensureAuthToken(server: String): String? {
        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        val cached = prefs.getString("auth_token", null)
        if (!cached.isNullOrBlank()) return cached
        val pwd = etAdminPassword.text.toString()
        if (pwd.isBlank()) return null
        val tok = client.login(server, pwd)
        prefs.edit().putString("auth_token", tok).apply()
        return tok
    }

    private fun refreshAuthToken(server: String): String? {
        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        prefs.edit().remove("auth_token").apply()
        val pwd = etAdminPassword.text.toString()
        if (pwd.isBlank()) return null
        val tok = client.login(server, pwd)
        prefs.edit().putString("auth_token", tok).apply()
        return tok
    }

    private fun startUploadUri(uri: Uri) {
        val server = currentServerUrl()
        layoutResult.visibility = View.GONE
        progressUpload.visibility = View.VISIBLE
        progressUpload.progress = 0
        tvStatus.text = "准备上传..."

        uiScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    var tok = ensureAuthToken(server)
                    try {
                        client.uploadUri(server, tok, contentResolver, uri) { pct, msg ->
                            runOnUiThread {
                                progressUpload.progress = pct
                                tvStatus.text = msg
                            }
                        }
                    } catch (e: Exception) {
                        val m = e.message.orEmpty()
                        if (m.contains("401") || m.contains("403")) {
                            tok = refreshAuthToken(server)
                            client.uploadUri(server, tok, contentResolver, uri) { pct, msg ->
                                runOnUiThread {
                                    progressUpload.progress = pct
                                    tvStatus.text = msg
                                }
                            }
                        } else {
                            throw e
                        }
                    }
                }
                showSuccess(res.code, "上传成功：${res.fileName}")
            } catch (e: Exception) {
                progressUpload.visibility = View.GONE
                tvStatus.text = "上传失败：${e.message}"
            }
        }
    }

    private fun startUploadText(txt: String) {
        val server = currentServerUrl()
        layoutResult.visibility = View.GONE
        progressUpload.visibility = View.VISIBLE
        progressUpload.isIndeterminate = true
        tvStatus.text = "正在上传文本..."

        uiScope.launch {
            try {
                val code = withContext(Dispatchers.IO) {
                    var tok = ensureAuthToken(server)
                    try {
                        client.shareText(server, tok, txt)
                    } catch (e: Exception) {
                        val m = e.message.orEmpty()
                        if (m.contains("401") || m.contains("403")) {
                            tok = refreshAuthToken(server)
                            client.shareText(server, tok, txt)
                        } else {
                            throw e
                        }
                    }
                }
                progressUpload.isIndeterminate = false
                showSuccess(code, "文本分享成功")
            } catch (e: Exception) {
                progressUpload.isIndeterminate = false
                progressUpload.visibility = View.GONE
                tvStatus.text = "上传失败：${e.message}"
            }
        }
    }

    private fun startFetch(code: String) {
        val server = currentServerUrl()
        tvFetchResult.visibility = View.VISIBLE
        tvFetchResult.text = "正在查询取件码 $code ..."

        uiScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    client.fetchByCode(server, code)
                }
                if (res.isText) {
                    tvFetchResult.text = res.textOrUrl
                    copyToClipboard("取件文本", res.textOrUrl)
                } else {
                    tvFetchResult.text = "文件：${res.fileName}\n已调用浏览器下载：${res.textOrUrl}"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.textOrUrl)))
                }
            } catch (e: Exception) {
                tvFetchResult.text = "取件失败：${e.message}"
            }
        }
    }

    private fun showSuccess(code: String, statusText: String) {
        lastCode = code
        progressUpload.visibility = View.GONE
        tvStatus.text = statusText
        tvPickupCode.text = "取件码：$code"
        layoutResult.visibility = View.VISIBLE
        copyToClipboard("取件码", code)
    }

    private fun currentServerUrl(): String {
        val raw = etServerUrl.text.toString().trim().trimEnd('/')
        return if (raw.isEmpty()) "https://file.lamkc.dpdns.org" else raw
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "已复制$label：$text", Toast.LENGTH_SHORT).show()
    }
}
