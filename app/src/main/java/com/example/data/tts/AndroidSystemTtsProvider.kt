package com.example.data.tts

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.TtsProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class AndroidSystemTtsProvider(
    private val appContext: Context,
) : TtsProvider {

    override val id: String = "android_system_tts"
    override val displayName: String = "Giọng đọc hệ thống Android (TTS)"
    override val requiresApiKey: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initDeferred = CompletableDeferred<Boolean>()
    private val synthMutex = Mutex()
    private val pendingSyntheses = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var cachedNativeVoices: Map<String, Voice> = emptyMap()
    private var activeCallback: ((Boolean) -> Unit)? = null

    init {
        mainHandler.post {
            try {
                tts = TextToSpeech(appContext) { status ->
                    val success = status == TextToSpeech.SUCCESS
                    isReady = success
                    if (success) {
                        runCatching { tts?.language = Locale("vi", "VN") }
                        attachListener()
                    }
                    if (!initDeferred.isCompleted) {
                        initDeferred.complete(success)
                    }
                }
            } catch (_: Exception) {
                if (!initDeferred.isCompleted) {
                    initDeferred.complete(false)
                }
            }
        }
    }

    private fun attachListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(true) }
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingSyntheses.remove(utteranceId)?.complete(true)
                }
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(false) }
                }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingSyntheses.remove(utteranceId)?.complete(false)
                }
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(false) }
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId != null) {
                    pendingSyntheses.remove(utteranceId)?.complete(false)
                }
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(false) }
                }
            }
        })
    }

    override suspend fun listVoices(): List<VoiceOption> {
        withTimeoutOrNull(2500L) { initDeferred.await() }

        val systemOptions = mutableListOf<VoiceOption>()
        if (isReady) {
            val nativeVoices = runCatching { tts?.voices.orEmpty() }.getOrDefault(emptySet())
            val viVoices = nativeVoices
                .filter { it.locale?.language.equals("vi", ignoreCase = true) }
                .sortedWith(compareBy<Voice> { it.isNetworkConnectionRequired }.thenBy { it.name })

            val voiceMap = mutableMapOf<String, Voice>()
            viVoices.forEachIndexed { idx, voice ->
                val optionId = "android_tts:${voice.name}"
                voiceMap[optionId] = voice
                val friendlyLabel = buildFriendlyVoiceName(idx, voice)
                systemOptions.add(
                    VoiceOption(
                        id = optionId,
                        name = friendlyLabel,
                        languageTag = voice.locale?.toLanguageTag() ?: "vi-VN",
                        providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                        isAvailableNow = true,
                        badge = if (voice.isNetworkConnectionRequired) "Android TTS · Mạng" else "Android TTS · Offline",
                    )
                )
            }
            cachedNativeVoices = voiceMap
        }

        if (systemOptions.isEmpty()) {
            systemOptions.add(
                VoiceOption(
                    id = DEFAULT_ANDROID_VOICE_ID,
                    name = "Giọng tiếng Việt mặc định (Android)",
                    languageTag = "vi-VN",
                    providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                    isAvailableNow = true,
                    badge = "Miễn phí · Có sẵn",
                )
            )
        }

        val stage2PreviewVoices = listOf(
            VoiceOption(
                id = "edge_vi_namminh",
                name = "Nam Minh (Giọng nam tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = false,
                badge = "Miễn phí trực tuyến · Sắp có",
            ),
            VoiceOption(
                id = "edge_vi_hoaimy",
                name = "Hoài My (Giọng nữ tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = false,
                badge = "Miễn phí trực tuyến · Sắp có",
            ),
        )

        return systemOptions + stage2PreviewVoices
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
    ) {
        val engine = tts
        if (!isReady || engine == null) {
            onSpeakingStateChanged(false)
            return
        }
        activeCallback = onSpeakingStateChanged

        mainHandler.post {
            runCatching {
                engine.stop()
                applyVoice(engine, voice, 1.0f)
                val utteranceId = "preview_${UUID.randomUUID()}"
                val speakResult = engine.speak(sampleText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (speakResult != TextToSpeech.SUCCESS) {
                    onSpeakingStateChanged(false)
                }
            }.onFailure {
                onSpeakingStateChanged(false)
            }
        }
    }

    override fun stopPreview() {
        mainHandler.post {
            runCatching { tts?.stop() }
            activeCallback?.invoke(false)
        }
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String = synthMutex.withLock {
        val ready = withTimeoutOrNull(5000L) { initDeferred.await() } == true
        val engine = tts
        if (!ready || !isReady || engine == null) {
            throw VietDubException.ExtractorFailed(
                "Bộ đọc giọng nói Android TTS chưa sẵn sàng trên thiết bị. Hãy kiểm tra cài đặt Text-to-Speech tiếng Việt."
            )
        }

        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            throw VietDubException.ExtractorFailed("Nội dung câu cần đọc bị trống.")
        }

        val outFile = File(outputFilePath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val utteranceId = "synth_${UUID.randomUUID()}"
        val doneDeferred = CompletableDeferred<Boolean>()
        pendingSyntheses[utteranceId] = doneDeferred

        val startResult = withContext(Dispatchers.Main) {
            runCatching {
                applyVoice(engine, voice, speechRate.coerceIn(0.6f, 2.0f))
                val params = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                }
                engine.synthesizeToFile(cleanText, params, outFile, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
        }

        if (startResult != TextToSpeech.SUCCESS) {
            pendingSyntheses.remove(utteranceId)
            throw VietDubException.ExtractorFailed(
                "Không thể tạo âm thanh TTS cho câu: \"${cleanText.take(40)}\"."
            )
        }

        val succeeded = withTimeoutOrNull(25_000L) { doneDeferred.await() } == true
        pendingSyntheses.remove(utteranceId)

        if (!succeeded || !outFile.exists() || outFile.length() <= 44L) {
            throw VietDubException.ExtractorFailed(
                "Tạo âm thanh TTS thất bại hoặc quá thời gian cho câu: \"${cleanText.take(40)}\"."
            )
        }

        outFile.absolutePath
    }

    private fun applyVoice(engine: TextToSpeech, voice: VoiceOption, speechRate: Float) {
        val native = cachedNativeVoices[voice.id]
        if (native != null) {
            engine.voice = native
        } else {
            engine.language = Locale("vi", "VN")
        }
        engine.setSpeechRate(speechRate)
    }

    override fun release() {
        pendingSyntheses.values.forEach { it.complete(false) }
        pendingSyntheses.clear()
        mainHandler.post {
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            isReady = false
            activeCallback = null
        }
    }

    private fun buildFriendlyVoiceName(index: Int, voice: Voice): String {
        val raw = voice.name.lowercase()
        val hint = when {
            raw.contains("vnb") || raw.contains("male") || raw.contains("nam") -> "Giọng nam"
            raw.contains("vna") || raw.contains("female") || raw.contains("nu") -> "Giọng nữ"
            else -> "Giọng #${index + 1}"
        }
        val mode = if (voice.isNetworkConnectionRequired) "chất lượng cao" else "offline"
        return "Tiếng Việt Android · $hint ($mode)"
    }

    companion object {
        const val DEFAULT_ANDROID_VOICE_ID = "android_tts:default_vi"
    }
}
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.TtsProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/**
 * Giọng đọc miễn phí tích hợp sẵn trên điện thoại Android (TextToSpeech).
 * Giai đoạn 1 dùng để liệt kê giọng tiếng Việt có trên máy và hỗ trợ nút Nghe thử.
 * Giai đoạn 2 sẽ mở rộng thêm xuất tệp âm thanh & giọng miễn phí trực tuyến (Nam Minh, Hoài My).
 */
class AndroidSystemTtsProvider(
    private val appContext: Context,
) : TtsProvider {

    override val id: String = "android_system_tts"
    override val displayName: String = "Giọng đọc hệ thống Android (TTS)"
    override val requiresApiKey: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initDeferred = CompletableDeferred<Boolean>()
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var cachedNativeVoices: Map<String, Voice> = emptyMap()
    private var activeCallback: ((Boolean) -> Unit)? = null

    init {
        mainHandler.post {
            try {
                tts = TextToSpeech(appContext) { status ->
                    val success = status == TextToSpeech.SUCCESS
                    isReady = success
                    if (success) {
                        runCatching { tts?.language = Locale("vi", "VN") }
                        attachListener()
                    }
                    if (!initDeferred.isCompleted) {
                        initDeferred.complete(success)
                    }
                }
            } catch (_: Exception) {
                if (!initDeferred.isCompleted) {
                    initDeferred.complete(false)
                }
            }
        }
    }

    private fun attachListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post { activeCallback?.invoke(true) }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post { activeCallback?.invoke(false) }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
                mainHandler.post { activeCallback?.invoke(false) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post { activeCallback?.invoke(false) }
            }
        })
    }

    override suspend fun listVoices(): List<VoiceOption> {
        withTimeoutOrNull(2500L) { initDeferred.await() }

        val systemOptions = mutableListOf<VoiceOption>()
        if (isReady) {
            val nativeVoices = runCatching { tts?.voices.orEmpty() }.getOrDefault(emptySet())
            val viVoices = nativeVoices
                .filter { it.locale?.language.equals("vi", ignoreCase = true) }
                .sortedWith(compareBy<Voice> { it.isNetworkConnectionRequired }.thenBy { it.name })

            val voiceMap = mutableMapOf<String, Voice>()
            viVoices.forEachIndexed { idx, voice ->
                val optionId = "android_tts:${voice.name}"
                voiceMap[optionId] = voice
                val friendlyLabel = buildFriendlyVoiceName(idx, voice)
                systemOptions.add(
                    VoiceOption(
                        id = optionId,
                        name = friendlyLabel,
                        languageTag = voice.locale?.toLanguageTag() ?: "vi-VN",
                        providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                        isAvailableNow = true,
                        badge = if (voice.isNetworkConnectionRequired) "Android TTS · Mạng" else "Android TTS · Offline",
                    )
                )
            }
            cachedNativeVoices = voiceMap
        }

        if (systemOptions.isEmpty()) {
            systemOptions.add(
                VoiceOption(
                    id = DEFAULT_ANDROID_VOICE_ID,
                    name = "Giọng tiếng Việt mặc định (Android)",
                    languageTag = "vi-VN",
                    providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                    isAvailableNow = true,
                    badge = "Miễn phí · Có sẵn",
                )
            )
        }

        // Hiển thị rõ 2 giọng miễn phí trực tuyến sẽ mở ở Giai đoạn 2
        val stage2PreviewVoices = listOf(
            VoiceOption(
                id = "edge_vi_namminh",
                name = "Nam Minh (Giọng nam tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = false,
                badge = "Miễn phí trực tuyến · GĐ2",
            ),
            VoiceOption(
                id = "edge_vi_hoaimy",
                name = "Hoài My (Giọng nữ tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = false,
                badge = "Miễn phí trực tuyến · GĐ2",
            ),
        )

        return systemOptions + stage2PreviewVoices
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
    ) {
        val engine = tts
        if (!isReady || engine == null) {
            onSpeakingStateChanged(false)
            return
        }
        activeCallback = onSpeakingStateChanged

        mainHandler.post {
            runCatching {
                engine.stop()
                val native = cachedNativeVoices[voice.id]
                if (native != null) {
                    engine.voice = native
                } else {
                    engine.language = Locale("vi", "VN")
                }
                engine.setSpeechRate(1.0f)
                val utteranceId = "preview_${UUID.randomUUID()}"
                val speakResult = engine.speak(sampleText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (speakResult != TextToSpeech.SUCCESS) {
                    onSpeakingStateChanged(false)
                }
            }.onFailure {
                onSpeakingStateChanged(false)
            }
        }
    }

    override fun stopPreview() {
        mainHandler.post {
            runCatching { tts?.stop() }
            activeCallback?.invoke(false)
        }
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String {
        throw VietDubException.FeaturePendingStage(
            "Xuất tệp âm thanh lồng tiếng từng câu sẽ được kích hoạt ở Giai đoạn 2."
        )
    }

    override fun release() {
        mainHandler.post {
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            isReady = false
            activeCallback = null
        }
    }

    private fun buildFriendlyVoiceName(index: Int, voice: Voice): String {
        val raw = voice.name.lowercase()
        val hint = when {
            raw.contains("vnb") || raw.contains("male") || raw.contains("nam") -> "Giọng nam"
            raw.contains("vna") || raw.contains("female") || raw.contains("nu") -> "Giọng nữ"
            else -> "Giọng #${index + 1}"
        }
        val mode = if (voice.isNetworkConnectionRequired) "chất lượng cao" else "offline"
        return "Tiếng Việt Android · $hint ($mode)"
    }

    companion object {
        const val DEFAULT_ANDROID_VOICE_ID = "android_tts:default_vi"
    }
}
