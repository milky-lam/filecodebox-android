package com.koen.filecodebox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private val client = FileCodeBoxClient()
    private val updater = AppUpdater()
    private val uiScope = CoroutineScope(Dispatchers.Main + Job())
    private var pendingApkFile: File? = null

    private val installPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val apk = pendingApkFile
            if (apk != null && updater.canInstallPackages(this)) {
                pendingApkFile = null
                startActivity(updater.buildInstallIntent(this, apk))
            }
        }

    private lateinit var tvServerBadge: TextView
    private lateinit var mainTabIndicator: View
    private lateinit var tabPickup: TextView
    private lateinit var tabSend: TextView
    private lateinit var layoutPickupCard: LinearLayout
    private lateinit var layoutSendCard: LinearLayout

    private lateinit var codeBoxes: List<EditText>
    private lateinit var layoutFetchResultCard: LinearLayout
    private lateinit var tvFetchTitle: TextView
    private lateinit var tvFetchResult: TextView
    private lateinit var btnFetchAction: MaterialButton

    private lateinit var subTabIndicator: View
    private lateinit var subTabFile: TextView
    private lateinit var subTabText: TextView
    private lateinit var btnDropzoneUpload: LinearLayout
    private lateinit var layoutTextInputArea: LinearLayout
    private lateinit var etShareText: EditText
    private lateinit var chipGroupExpire: ChipGroup
    private lateinit var progressUpload: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var layoutResult: LinearLayout
    private lateinit var tvPickupCode: TextView

    private var isPickupTab = true
    private var isFileSubTab = true
    private var lastCode: String = ""
    private var lastFetchedUrl: String = ""
    private var lastFetchedText: String = ""
    private var lastFetchedIsText: Boolean = true

    private val pickFileLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) startUploadUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvServerBadge = findViewById(R.id.tvServerBadge)
        mainTabIndicator = findViewById(R.id.mainTabIndicator)
        tabPickup = findViewById(R.id.tabPickup)
        tabSend = findViewById(R.id.tabSend)
        layoutPickupCard = findViewById(R.id.layoutPickupCard)
        layoutSendCard = findViewById(R.id.layoutSendCard)

        codeBoxes = listOf(
            findViewById(R.id.etCode1),
            findViewById(R.id.etCode2),
            findViewById(R.id.etCode3),
            findViewById(R.id.etCode4),
            findViewById(R.id.etCode5),
        )
        layoutFetchResultCard = findViewById(R.id.layoutFetchResultCard)
        tvFetchTitle = findViewById(R.id.tvFetchTitle)
        tvFetchResult = findViewById(R.id.tvFetchResult)
        btnFetchAction = findViewById(R.id.btnFetchAction)

        subTabIndicator = findViewById(R.id.subTabIndicator)
        subTabFile = findViewById(R.id.subTabFile)
        subTabText = findViewById(R.id.subTabText)
        btnDropzoneUpload = findViewById(R.id.btnDropzoneUpload)
        layoutTextInputArea = findViewById(R.id.layoutTextInputArea)
        etShareText = findViewById(R.id.etShareText)
        chipGroupExpire = findViewById(R.id.chipGroupExpire)
        progressUpload = findViewById(R.id.progressUpload)
        tvStatus = findViewById(R.id.tvStatus)
        layoutResult = findViewById(R.id.layoutResult)
        tvPickupCode = findViewById(R.id.tvPickupCode)

        refreshServerBadge()
        setupCodeInputs()
        initTabIndicators()
        applyPressBounce(findViewById(R.id.btnFetch))
        applyPressBounce(btnDropzoneUpload)
        applyPressBounce(findViewById(R.id.btnSendText))
        applyPressBounce(findViewById(R.id.btnOpenSettings))

        findViewById<ImageButton>(R.id.btnOpenSettings).setOnClickListener {
            showSettingsSheet()
        }

        tabPickup.setOnClickListener { switchMainTab(isPickup = true) }
        tabSend.setOnClickListener { switchMainTab(isPickup = false) }

        subTabFile.setOnClickListener { switchSendSubTab(isFile = true) }
        subTabText.setOnClickListener { switchSendSubTab(isFile = false) }

        findViewById<TextView>(R.id.btnClearCode).setOnClickListener {
            codeBoxes.forEach { it.setText("") }
            codeBoxes.first().requestFocus()
            layoutFetchResultCard.visibility = View.GONE
        }

        findViewById<TextView>(R.id.btnPasteCode).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
            if (clip.isEmpty()) {
                Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fillCodeBoxes(clip)
            if (collectPickupCode().length >= 5) {
                startFetch(collectPickupCode())
            }
        }

        findViewById<View>(R.id.btnFetch).setOnClickListener {
            val code = collectPickupCode()
            if (code.isEmpty()) {
                Toast.makeText(this, "请输入取件码", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startFetch(code)
        }

        btnFetchAction.setOnClickListener {
            if (lastFetchedIsText) {
                copyToClipboard("取件文本", lastFetchedText)
            } else if (lastFetchedUrl.isNotBlank()) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(lastFetchedUrl)))
            }
        }

        btnDropzoneUpload.setOnClickListener {
            pickFileLauncher.launch("*/*")
        }

        findViewById<View>(R.id.btnSendText).setOnClickListener {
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
            val link = "${currentServerUrl()}/#/?code=$lastCode"
            copyToClipboard("取件链接", link)
        }

        handleShareIntent(intent)
        if (intent?.action != Intent.ACTION_SEND) {
            checkForUpdates(silent = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        if (intent?.action != Intent.ACTION_SEND) {
            checkForUpdates(silent = true)
        }
    }

    private fun initTabIndicators() {
        tabPickup.post {
            val w = tabPickup.width
            if (w > 0) {
                mainTabIndicator.layoutParams = mainTabIndicator.layoutParams.apply { width = w }
                mainTabIndicator.translationX = if (isPickupTab) 0f else w.toFloat()
            }
        }
        subTabFile.post {
            val w = subTabFile.width
            if (w > 0) {
                subTabIndicator.layoutParams = subTabIndicator.layoutParams.apply { width = w }
                subTabIndicator.translationX = if (isFileSubTab) 0f else w.toFloat()
            }
        }
    }

    private fun applyPressBounce(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(OvershootInterpolator(1.5f)).start()
            }
            false
        }
    }

    private fun switchMainTab(isPickup: Boolean) {
        if (isPickupTab == isPickup) return
        isPickupTab = isPickup

        val targetX = if (isPickup) 0f else tabPickup.width.toFloat()
        if (tabPickup.width > 0) {
            mainTabIndicator.layoutParams = mainTabIndicator.layoutParams.apply { width = tabPickup.width }
            mainTabIndicator.animate()
                .translationX(targetX)
                .setDuration(240)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }

        val incoming = if (isPickup) layoutPickupCard else layoutSendCard
        val outgoing = if (isPickup) layoutSendCard else layoutPickupCard
        val shift = (resources.displayMetrics.density * 28f) * (if (isPickup) -1f else 1f)

        tabPickup.setTextColor(Color.parseColor(if (isPickup) "#F4F4F5" else "#A1A1AA"))
        tabSend.setTextColor(Color.parseColor(if (isPickup) "#A1A1AA" else "#F4F4F5"))

        outgoing.animate().cancel()
        incoming.animate().cancel()

        outgoing.animate()
            .alpha(0f)
            .translationX(-shift)
            .setDuration(160)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                outgoing.visibility = View.INVISIBLE
                outgoing.alpha = 1f
                outgoing.translationX = 0f
            }
            .start()

        incoming.alpha = 0f
        incoming.translationX = shift
        incoming.visibility = View.VISIBLE
        incoming.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(230)
            .setStartDelay(50)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    private fun switchSendSubTab(isFile: Boolean) {
        if (isFileSubTab == isFile) return
        isFileSubTab = isFile

        val targetX = if (isFile) 0f else subTabFile.width.toFloat()
        if (subTabFile.width > 0) {
            subTabIndicator.layoutParams = subTabIndicator.layoutParams.apply { width = subTabFile.width }
            subTabIndicator.animate()
                .translationX(targetX)
                .setDuration(210)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }

        subTabFile.setTextColor(Color.parseColor(if (isFile) "#F4F4F5" else "#A1A1AA"))
        subTabText.setTextColor(Color.parseColor(if (isFile) "#A1A1AA" else "#F4F4F5"))

        val incoming = if (isFile) btnDropzoneUpload else layoutTextInputArea
        val outgoing = if (isFile) layoutTextInputArea else btnDropzoneUpload
        val shift = (resources.displayMetrics.density * 20f) * (if (isFile) -1f else 1f)

        outgoing.animate().cancel()
        incoming.animate().cancel()

        outgoing.animate()
            .alpha(0f)
            .translationX(-shift)
            .setDuration(140)
            .withEndAction {
                outgoing.visibility = View.INVISIBLE
                outgoing.alpha = 1f
                outgoing.translationX = 0f
            }
            .start()

        incoming.alpha = 0f
        incoming.translationX = shift
        incoming.visibility = View.VISIBLE
        incoming.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(210)
            .setStartDelay(40)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    private fun setupCodeInputs() {
        var programmatic = false
        codeBoxes.forEachIndexed { idx, et ->
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (programmatic) return
                    val txt = s?.toString()?.trim().orEmpty()
                    if (txt.length > 1 && idx == 0) {
                        programmatic = true
                        fillCodeBoxes(txt)
                        programmatic = false
                        return
                    }
                    if (txt.length == 1 && idx < codeBoxes.lastIndex) {
                        codeBoxes[idx + 1].requestFocus()
                    }
                }
            })
            et.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DEL && event.action == KeyEvent.ACTION_DOWN) {
                    if (et.text.isNullOrEmpty() && idx > 0) {
                        codeBoxes[idx - 1].setText("")
                        codeBoxes[idx - 1].requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }
    }

    private fun fillCodeBoxes(raw: String) {
        val clean = raw.replace(Regex("[^A-Za-z0-9]"), "")
        for (i in codeBoxes.indices) {
            if (i < codeBoxes.lastIndex) {
                codeBoxes[i].setText(if (i < clean.length) clean[i].toString() else "")
            } else {
                val rest = if (clean.length > i) clean.substring(i) else ""
                codeBoxes[i].setText(rest)
                codeBoxes[i].setSelection(rest.length)
            }
        }
        codeBoxes.last().requestFocus()
    }

    private fun collectPickupCode(): String {
        return codeBoxes.joinToString("") { it.text.toString().trim() }
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val etUrl = view.findViewById<EditText>(R.id.etServerUrl)
        val etPwd = view.findViewById<EditText>(R.id.etAdminPassword)
        val btnSave = view.findViewById<View>(R.id.btnSaveSettings)
        val tvVersion = view.findViewById<TextView>(R.id.tvAppVersion)
        val btnCheckUpdate = view.findViewById<View>(R.id.btnCheckUpdate)

        tvVersion.text = "当前版本 v${AppUpdater.currentVersionName(this)}"

        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        etUrl.setText(prefs.getString("server_url", "https://file.lamkc.dpdns.org"))
        etPwd.setText(prefs.getString("admin_pwd", ""))

        btnSave.setOnClickListener {
            val u = etUrl.text.toString().trim().trimEnd('/').ifEmpty { "https://file.lamkc.dpdns.org" }
            val p = etPwd.text.toString()
            prefs.edit()
                .putString("server_url", u)
                .putString("admin_pwd", p)
                .remove("auth_token")
                .apply()
            refreshServerBadge()
            dialog.dismiss()
            Toast.makeText(this, "服务器与密码已保存", Toast.LENGTH_SHORT).show()
        }

        btnCheckUpdate.setOnClickListener {
            dialog.dismiss()
            checkForUpdates(silent = false)
        }

        dialog.setContentView(view)
        dialog.show()
    }

    private fun checkForUpdates(silent: Boolean) {
        if (!silent) {
            Toast.makeText(this, "正在检查新版本...", Toast.LENGTH_SHORT).show()
        }
        val localVer = AppUpdater.currentVersionName(this)
        uiScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { updater.checkLatestRelease() }
                if (release == null || !AppUpdater.isNewerVersion(release.versionName, localVer)) {
                    if (!silent) {
                        Toast.makeText(this@MainActivity, "当前已是最新版本 (v$localVer)", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                showUpdateAvailableDialog(release, localVer)
            } catch (e: Exception) {
                if (!silent) {
                    Toast.makeText(this@MainActivity, "检查更新失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: ReleaseInfo, localVer: String) {
        val sizeStr = if (release.sizeBytes > 0) {
            String.format("%.1f MB", release.sizeBytes / 1024.0 / 1024.0)
        } else {
            "未知大小"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("发现新版本 ${release.tagName}")
            .setMessage("当前版本：v$localVer\n最新版本：${release.tagName}（$sizeStr）\n\n更新内容：\n${release.releaseNotes}")
            .setPositiveButton("立即更新") { _, _ ->
                startDownloadAndInstall(release)
            }
            .setNegativeButton("暂不更新", null)
            .show()
    }

    private fun startDownloadAndInstall(release: ReleaseInfo) {
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            setPadding(48, 32, 48, 12)
        }
        val statusView = TextView(this).apply {
            text = "正在连接 GitHub 下载安装包..."
            setPadding(48, 8, 48, 24)
            textSize = 13f
            setTextColor(Color.parseColor("#A1A1AA"))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(progressBar)
            addView(statusView)
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("正在下载 ${release.tagName}")
            .setView(container)
            .setCancelable(false)
            .create()
        dlg.show()

        uiScope.launch {
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    updater.downloadApk(this@MainActivity, release.apkUrl) { pct, dlMb, totalMb ->
                        runOnUiThread {
                            progressBar.progress = pct
                            statusView.text = if (totalMb > 0) {
                                String.format("已下载 %.1f / %.1f MB (%d%%)", dlMb, totalMb, pct)
                            } else {
                                String.format("已下载 %.1f MB...", dlMb)
                            }
                        }
                    }
                }
                dlg.dismiss()
                installApkFile(apkFile)
            } catch (e: Exception) {
                dlg.dismiss()
                Toast.makeText(this@MainActivity, "下载更新失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun installApkFile(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !updater.canInstallPackages(this)) {
            pendingApkFile = apkFile
            MaterialAlertDialogBuilder(this)
                .setTitle("需要安装权限")
                .setMessage("请在系统设置中允许「快递柜」安装未知应用，授权后将自动继续安装。")
                .setPositiveButton("去授权") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                    installPermissionLauncher.launch(intent)
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        startActivity(updater.buildInstallIntent(this, apkFile))
    }

    private fun refreshServerBadge() {
        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        val url = prefs.getString("server_url", "https://file.lamkc.dpdns.org") ?: "https://file.lamkc.dpdns.org"
        val host = url.removePrefix("https://").removePrefix("http://").trimEnd('/')
        val hasPwd = !prefs.getString("admin_pwd", "").isNullOrBlank()
        tvServerBadge.text = if (hasPwd) "● $host · 已配置密码" else "● $host · 访客模式"
        tvServerBadge.setTextColor(Color.parseColor(if (hasPwd) "#34D399" else "#A1A1AA"))
    }

    private fun selectedExpire(): Pair<Int, String> {
        return when (chipGroupExpire.checkedChipId) {
            R.id.chip7Days -> 7 to "day"
            R.id.chip1Count -> 1 to "count"
            else -> 1 to "day"
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        switchMainTab(isPickup = false)
        val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (streamUri != null) {
            switchSendSubTab(isFile = true)
            startUploadUri(streamUri)
            return
        }
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!sharedText.isNullOrBlank()) {
            switchSendSubTab(isFile = false)
            etShareText.setText(sharedText)
            startUploadText(sharedText)
        }
    }

    private fun ensureAuthToken(server: String): String? {
        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        val cached = prefs.getString("auth_token", null)
        if (!cached.isNullOrBlank()) return cached
        val pwd = prefs.getString("admin_pwd", "").orEmpty()
        if (pwd.isBlank()) return null
        val tok = client.login(server, pwd)
        prefs.edit().putString("auth_token", tok).apply()
        return tok
    }

    private fun refreshAuthToken(server: String): String? {
        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        prefs.edit().remove("auth_token").apply()
        val pwd = prefs.getString("admin_pwd", "").orEmpty()
        if (pwd.isBlank()) return null
        val tok = client.login(server, pwd)
        prefs.edit().putString("auth_token", tok).apply()
        return tok
    }

    private fun startUploadUri(uri: Uri) {
        val server = currentServerUrl()
        val (expVal, expStyle) = selectedExpire()
        layoutResult.visibility = View.GONE
        progressUpload.visibility = View.VISIBLE
        progressUpload.isIndeterminate = false
        progressUpload.progress = 0
        tvStatus.text = "准备上传..."

        uiScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    var tok = ensureAuthToken(server)
                    try {
                        client.uploadUri(server, tok, contentResolver, uri, expVal, expStyle) { pct, msg ->
                            runOnUiThread {
                                progressUpload.progress = pct
                                tvStatus.text = msg
                            }
                        }
                    } catch (e: Exception) {
                        val m = e.message.orEmpty()
                        if (m.contains("401") || m.contains("403")) {
                            tok = refreshAuthToken(server)
                            client.uploadUri(server, tok, contentResolver, uri, expVal, expStyle) { pct, msg ->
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
        val (expVal, expStyle) = selectedExpire()
        layoutResult.visibility = View.GONE
        progressUpload.visibility = View.VISIBLE
        progressUpload.isIndeterminate = true
        tvStatus.text = "正在生成取件码..."

        uiScope.launch {
            try {
                val code = withContext(Dispatchers.IO) {
                    var tok = ensureAuthToken(server)
                    try {
                        client.shareText(server, tok, txt, expVal, expStyle)
                    } catch (e: Exception) {
                        val m = e.message.orEmpty()
                        if (m.contains("401") || m.contains("403")) {
                            tok = refreshAuthToken(server)
                            client.shareText(server, tok, txt, expVal, expStyle)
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
        layoutFetchResultCard.visibility = View.VISIBLE
        tvFetchTitle.text = "正在提取..."
        tvFetchResult.text = "正在向服务器查询取件码 $code ..."
        btnFetchAction.visibility = View.GONE

        uiScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    client.fetchByCode(server, code)
                }
                lastFetchedIsText = res.isText
                btnFetchAction.visibility = View.VISIBLE
                if (res.isText) {
                    lastFetchedText = res.textOrUrl
                    tvFetchTitle.text = "提取成功 · 文本内容"
                    tvFetchResult.text = res.textOrUrl
                    btnFetchAction.text = "复制文本"
                    copyToClipboard("取件文本", res.textOrUrl)
                } else {
                    lastFetchedUrl = res.textOrUrl
                    tvFetchTitle.text = "提取成功 · 文件"
                    tvFetchResult.text = "文件名：${res.fileName}\n点击下方按钮立即下载"
                    btnFetchAction.text = "下载文件"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.textOrUrl)))
                }
            } catch (e: Exception) {
                tvFetchTitle.text = "提取失败"
                tvFetchResult.text = e.message ?: "未知错误"
                btnFetchAction.visibility = View.GONE
            }
        }
    }

    private fun showSuccess(code: String, statusText: String) {
        lastCode = code
        progressUpload.visibility = View.GONE
        tvStatus.text = statusText
        tvPickupCode.text = code
        layoutResult.alpha = 0f
        layoutResult.scaleX = 0.94f
        layoutResult.scaleY = 0.94f
        layoutResult.visibility = View.VISIBLE
        layoutResult.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240)
            .setInterpolator(OvershootInterpolator(1.2f))
            .start()
        copyToClipboard("取件码", code)
    }

    private fun currentServerUrl(): String {
        val prefs = getSharedPreferences("fcb_prefs", Context.MODE_PRIVATE)
        val raw = (prefs.getString("server_url", "https://file.lamkc.dpdns.org") ?: "").trim().trimEnd('/')
        return if (raw.isEmpty()) "https://file.lamkc.dpdns.org" else raw
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "已复制$label", Toast.LENGTH_SHORT).show()
    }
}
