package com.koen.filecodebox

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class UploadResult(
    val code: String,
    val fileName: String
)

data class FetchResult(
    val isText: Boolean,
    val fileName: String,
    val textOrUrl: String
)

class FileCodeBoxClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    fun login(baseUrl: String, password: String): String {
        val cleanBase = baseUrl.trimEnd('/')
        val body = JSONObject().put("password", password)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url("$cleanBase/admin/login").post(body).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("登录失败 (${resp.code}): $raw")
            val json = JSONObject(raw)
            if (json.optInt("code", 200) != 200) {
                throw IOException(json.optString("detail", raw))
            }
            return json.getJSONObject("detail").getString("token")
        }
    }

    private fun Request.Builder.withAuth(token: String?): Request.Builder {
        if (!token.isNullOrBlank()) {
            header("Authorization", "Bearer $token")
        }
        return this
    }

    fun shareText(
        baseUrl: String,
        token: String?,
        text: String,
        expireValue: Int = 1,
        expireStyle: String = "day"
    ): String {
        val url = "${baseUrl.trimEnd('/')}/share/text/"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("text", text)
            .addFormDataPart("expire_value", expireValue.toString())
            .addFormDataPart("expire_style", expireStyle)
            .build()

        val req = Request.Builder().url(url).withAuth(token).post(body).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: $raw")
            val json = JSONObject(raw)
            if (json.optInt("code", 200) != 200) {
                throw IOException(json.optString("detail", raw))
            }
            return json.getJSONObject("detail").getString("code")
        }
    }

    fun uploadUri(
        baseUrl: String,
        token: String?,
        resolver: ContentResolver,
        uri: Uri,
        expireValue: Int = 1,
        expireStyle: String = "day",
        onProgress: (Int, String) -> Unit
    ): UploadResult {
        val (fileName, fileSize) = queryFileMeta(resolver, uri)
        val cleanBase = baseUrl.trimEnd('/')

        if (fileSize in 1..(10L * 1024 * 1024)) {
            onProgress(20, "正在上传 $fileName ...")
            val code = directUpload(cleanBase, token, resolver, uri, fileName, fileSize, expireValue, expireStyle)
            onProgress(100, "上传完成")
            return UploadResult(code, fileName)
        }

        val chunkSize = 5 * 1024 * 1024
        onProgress(5, "正在校验文件 ($fileName) ...")
        val fileHash = sha256OfUri(resolver, uri)

        val initJson = JSONObject()
            .put("file_name", fileName)
            .put("chunk_size", chunkSize)
            .put("file_size", fileSize)
            .put("file_hash", fileHash)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val initReq = Request.Builder()
            .url("$cleanBase/chunk/upload/init/")
            .withAuth(token)
            .post(initJson)
            .build()

        val uploadId: String
        val totalChunks: Int
        val uploadedSet = HashSet<Int>()

        client.newCall(initReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("初始化分片失败 (${resp.code}): $raw")
            val json = JSONObject(raw)
            if (json.optInt("code", 200) != 200) {
                throw IOException(json.optString("detail", raw))
            }
            val detail = json.getJSONObject("detail")
            uploadId = detail.getString("upload_id")
            totalChunks = detail.getInt("total_chunks")
            val arr = detail.optJSONArray("uploaded_chunks")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    uploadedSet.add(arr.getInt(i))
                }
            }
        }

        val permits = Semaphore(3)
        val pool = Executors.newFixedThreadPool(3)
        val completed = AtomicInteger(uploadedSet.size)
        val firstError = AtomicReference<Throwable?>(null)

        try {
            resolver.openInputStream(uri)?.use { input ->
                for (index in 0 until totalChunks) {
                    if (firstError.get() != null) break
                    val buf = ByteArray(chunkSize)
                    var readTotal = 0
                    while (readTotal < chunkSize) {
                        val n = input.read(buf, readTotal, chunkSize - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    if (readTotal <= 0) break

                    if (uploadedSet.contains(index)) continue

                    permits.acquire()
                    if (firstError.get() != null) {
                        permits.release()
                        break
                    }
                    val chunkBytes = if (readTotal == buf.size) buf else buf.copyOf(readTotal)
                    pool.submit {
                        try {
                            uploadChunkWithRetry(cleanBase, token, uploadId, index, fileName, chunkBytes)
                            val done = completed.incrementAndGet()
                            val pct = 10 + (done * 85 / totalChunks).coerceAtMost(85)
                            onProgress(pct, "3线程并发上传中 ($done/$totalChunks) ...")
                        } catch (t: Throwable) {
                            firstError.compareAndSet(null, t)
                        } finally {
                            permits.release()
                        }
                    }
                }
            } ?: throw IOException("无法读取所选文件")
        } finally {
            pool.shutdown()
            pool.awaitTermination(30, TimeUnit.MINUTES)
        }

        firstError.get()?.let { throw IOException(it.message ?: "分片上传失败", it) }

        onProgress(96, "正在合并文件...")
        val completeBody = JSONObject()
            .put("expire_value", expireValue)
            .put("expire_style", expireStyle)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val completeReq = Request.Builder()
            .url("$cleanBase/chunk/upload/complete/$uploadId")
            .withAuth(token)
            .post(completeBody)
            .build()

        client.newCall(completeReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("合并失败 (${resp.code}): $raw")
            val json = JSONObject(raw)
            if (json.optInt("code", 200) != 200) {
                throw IOException(json.optString("detail", raw))
            }
            val code = json.getJSONObject("detail").getString("code")
            onProgress(100, "上传完成")
            return UploadResult(code, fileName)
        }
    }

    fun fetchByCode(baseUrl: String, code: String): FetchResult {
        val cleanBase = baseUrl.trimEnd('/')
        val body = JSONObject().put("code", code.trim())
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url("$cleanBase/share/select/").post(body).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: $raw")
            val json = JSONObject(raw)
            if (json.optInt("code", 200) != 200) {
                throw IOException(json.optString("detail", raw))
            }
            val detail = json.getJSONObject("detail")
            val text = detail.optString("text", "")
            val name = detail.optString("name", "文件")
            val isText = !text.startsWith("/share/download") && !text.startsWith("http")
            val resolved = if (text.startsWith("/")) "$cleanBase$text" else text
            return FetchResult(isText, name, resolved)
        }
    }

    private fun uploadChunkWithRetry(
        cleanBase: String,
        token: String?,
        uploadId: String,
        index: Int,
        fileName: String,
        chunkBytes: ByteArray
    ) {
        var lastErr: IOException? = null
        for (attempt in 1..2) {
            try {
                val partBody = chunkBytes.toRequestBody("application/octet-stream".toMediaType())
                val mp = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("chunk", fileName, partBody)
                    .build()

                val chunkReq = Request.Builder()
                    .url("$cleanBase/chunk/upload/chunk/$uploadId/$index")
                    .withAuth(token)
                    .post(mp)
                    .build()
                client.newCall(chunkReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("分片 $index 上传失败 (${resp.code}): $raw")
                    }
                }
                return
            } catch (e: IOException) {
                lastErr = e
                if (attempt == 2) throw e
            }
        }
        if (lastErr != null) throw lastErr
    }

    private fun directUpload(
        cleanBase: String,
        token: String?,
        resolver: ContentResolver,
        uri: Uri,
        fileName: String,
        fileSize: Long,
        expireValue: Int,
        expireStyle: String
    ): String {
        val streamBody = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = fileSize
            override fun writeTo(sink: BufferedSink) {
                resolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        sink.write(buf, 0, r)
                    }
                } ?: throw IOException("无法打开文件")
            }
        }
        val mp = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("expire_value", expireValue.toString())
            .addFormDataPart("expire_style", expireStyle)
            .addFormDataPart("file", fileName, streamBody)
            .build()

        val req = Request.Builder().url("$cleanBase/share/file/").withAuth(token).post(mp).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: $raw")
            val json = JSONObject(raw)
            if (json.optInt("code", 200) != 200) {
                throw IOException(json.optString("detail", raw))
            }
            return json.getJSONObject("detail").getString("code")
        }
    }

    private fun queryFileMeta(resolver: ContentResolver, uri: Uri): Pair<String, Long> {
        var name = "shared_file_${System.currentTimeMillis()}"
        var size = -1L
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) cursor.getString(nameIdx)?.let { name = it }
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        if (size <= 0) {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0) size = afd.length
            }
        }
        return name to size
    }

    private fun sha256OfUri(resolver: ContentResolver, uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        resolver.openInputStream(uri)?.use { input ->
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        } ?: throw IOException("无法读取文件以计算哈希")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
