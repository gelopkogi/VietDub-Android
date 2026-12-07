package com.example.data.translation

import com.example.domain.model.SubtitleCue
import com.example.domain.model.VietDubException
import com.example.domain.provider.TranslationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Dịch phụ đề miễn phí trực tiếp từ thiết bị bằng Google Dịch (không cần khóa API).
 * Gom lô thông minh theo ký tự và giữ tuyệt đối đúng thứ tự/mốc thời gian từng câu.
 */
class FreeGoogleTranslationProvider(
    private val httpClient: OkHttpClient,
) : TranslationProvider {

    override val id: String = "google_translate_free"
    override val displayName: String = "Google Dịch miễn phí"
    override val requiresApiKey: Boolean = false

    private val activeCall = AtomicReference<Call?>(null)

    fun cancelActive() {
        activeCall.getAndSet(null)?.cancel()
    }

    override suspend fun translateCues(
        cues: List<SubtitleCue>,
        sourceLang: String,
        targetLang: String,
        onProgress: (translatedCount: Int, totalCount: Int, statusMessage: String) -> Unit,
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) return@withContext emptyList()

        val normalizedSrc = sourceLang.ifBlank { "auto" }
        val normalizedTarget = targetLang.ifBlank { "vi" }

        // Nếu nguồn trùng đích (ví dụ phụ đề đã là tiếng Việt), giữ nguyên nhanh không cần gọi mạng
        if (!normalizedSrc.equals("auto", ignoreCase = true) &&
            normalizedSrc.substringBefore("-").equals(normalizedTarget.substringBefore("-"), ignoreCase = true)
        ) {
            onProgress(cues.size, cues.size, "Phụ đề đã trùng ngôn ngữ đích (${normalizedTarget.uppercase()}).")
            return@withContext cues.map { it.copy(translatedText = it.originalText) }
        }

        val batches = createBatches(cues)
        val translatedResults = ArrayList<SubtitleCue>(cues.size)
        var doneCount = 0

        onProgress(0, cues.size, "Đang dịch 0/${cues.size} câu bằng Google Dịch miễn phí...")

        for ((batchIdx, batch) in batches.withIndex()) {
            currentCoroutineContext().ensureActive()

            val translatedTexts = translateBatchPreservingAlignment(
                batch = batch,
                sourceLang = normalizedSrc,
                targetLang = normalizedTarget,
            )

            for (i in batch.indices) {
                val cue = batch[i]
                val translated = translatedTexts.getOrElse(i) { cue.originalText }.trim()
                translatedResults.add(
                    cue.copy(translatedText = translated.ifBlank { cue.originalText })
                )
            }

            doneCount += batch.size
            onProgress(
                doneCount,
                cues.size,
                "Đang dịch câu $doneCount/${cues.size} (lô ${batchIdx + 1}/${batches.size})..."
            )

            if (batchIdx < batches.lastIndex) {
                delay(BATCH_PAUSE_MS)
            }
        }

        translatedResults
    }

    private suspend fun translateBatchPreservingAlignment(
        batch: List<SubtitleCue>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        val sanitizedLines = batch.map { sanitizeSingleLine(it.originalText) }
        if (sanitizedLines.size == 1) {
            return listOf(requestSingleTranslation(sanitizedLines[0], sourceLang, targetLang))
        }

        val joined = sanitizedLines.joinToString("\n")
        val rawTranslated = requestSingleTranslation(joined, sourceLang, targetLang)
        val splitLines = rawTranslated
            .replace("\r\n", "\n")
            .split("\n")
            .map { it.trim() }

        // Bảo toàn 1-1 theo số dòng: nếu khớp số lượng câu thì trả ngay
        if (splitLines.size == sanitizedLines.size && splitLines.none { it.isEmpty() }) {
            return splitLines
        }

        // Nếu số dòng bị gộp/tách do câu dài, dịch lẻ từng câu trong lô đó để không bao giờ lệch mốc thời gian
        val fallback = mutableListOf<String>()
        for (line in sanitizedLines) {
            currentCoroutineContext().ensureActive()
            val single = requestSingleTranslation(line, sourceLang, targetLang)
            fallback.add(single.replace("\n", " ").trim())
            delay(SINGLE_FALLBACK_PAUSE_MS)
        }
        return fallback
    }

    private suspend fun requestSingleTranslation(
        text: String,
        sourceLang: String,
        targetLang: String,
    ): String {
        if (text.isBlank()) return ""

        var attempt = 0
        while (attempt < MAX_RETRIES) {
            currentCoroutineContext().ensureActive()
            val formBody = FormBody.Builder()
                .add("client", "gtx")
                .add("sl", sourceLang)
                .add("tl", targetLang)
                .add("dt", "t")
                .add("q", text)
                .build()

            val request = Request.Builder()
                .url("https://translate.googleapis.com/translate_a/single")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
                .post(formBody)
                .build()

            val call = httpClient.newCall(request)
            activeCall.set(call)
            try {
                call.execute().use { response ->
                    when {
                        response.code == 429 || response.code == 503 -> {
                            throw VietDubException.RateLimited(
                                "Google Dịch miễn phí đang tạm giới hạn tần suất (mã ${response.code}). Hãy đợi 1–2 phút rồi thử lại."
                            )
                        }
                        !response.isSuccessful -> {
                            throw VietDubException.TranslationFailed(
                                "Google Dịch trả về lỗi HTTP ${response.code}. Vui lòng thử lại sau."
                            )
                        }
                        else -> {
                            val body = response.body?.string().orEmpty()
                            return parseGoogleTranslateResponse(body)
                        }
                    }
                }
            } catch (e: VietDubException.RateLimited) {
                throw e
            } catch (e: IOException) {
                if (call.isCanceled()) {
                    throw CancellationException("Người dùng đã hủy quá trình dịch.", e)
                }
                attempt++
                if (attempt >= MAX_RETRIES) {
                    throw VietDubException.NoNetwork(
                        "Mất kết nối mạng khi đang dịch phụ đề. Kiểm tra Wi-Fi/4G rồi thử lại.",
                        e
                    )
                }
                delay(500L * attempt)
            } catch (e: VietDubException) {
                throw e
            } catch (e: Exception) {
                throw VietDubException.TranslationFailed(
                    "Không phân tích được kết quả trả về từ Google Dịch miễn phí.",
                    e
                )
            } finally {
                activeCall.compareAndSet(call, null)
            }
        }

        throw VietDubException.TranslationFailed("Không hoàn tất được yêu cầu dịch sau nhiều lần thử.")
    }

    private fun parseGoogleTranslateResponse(jsonBody: String): String {
        val root = JSONArray(jsonBody)
        val sentences = root.optJSONArray(0)
            ?: throw VietDubException.TranslationFailed("Phản hồi từ Google Dịch không hợp lệ.")
        val sb = StringBuilder()
        for (i in 0 until sentences.length()) {
            val pair = sentences.optJSONArray(i) ?: continue
            val piece = pair.optString(0, "")
            sb.append(piece)
        }
        return sb.toString().trim()
    }

    private fun createBatches(cues: List<SubtitleCue>): List<List<SubtitleCue>> {
        val batches = mutableListOf<List<SubtitleCue>>()
        var current = mutableListOf<SubtitleCue>()
        var currentChars = 0

        for (cue in cues) {
            val lineLen = cue.originalText.length + 1
            val wouldOverflow = current.isNotEmpty() &&
                (currentChars + lineLen > MAX_BATCH_CHARS || current.size >= MAX_BATCH_CUES)
            if (wouldOverflow) {
                batches.add(current)
                current = mutableListOf()
                currentChars = 0
            }
            current.add(cue)
            currentChars += lineLen
        }
        if (current.isNotEmpty()) {
            batches.add(current)
        }
        return batches
    }

    private fun sanitizeSingleLine(text: String): String {
        return text.replace(Regex("""[\r\n]+"""), " ").replace(Regex("""\s+"""), " ").trim()
    }

    companion object {
        private const val MAX_BATCH_CHARS = 1350
        private const val MAX_BATCH_CUES = 16
        private const val BATCH_PAUSE_MS = 180L
        private const val SINGLE_FALLBACK_PAUSE_MS = 120L
        private const val MAX_RETRIES = 2
    }
}
