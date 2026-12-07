package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.storage.SettingsRepository
import com.example.data.storage.SrtFileExporter
import com.example.data.subtitle.CompositeSubtitleExtractor
import com.example.data.subtitle.SrtVttParser
import com.example.data.subtitle.YouTubeInnerTubeExtractor
import com.example.data.subtitle.YoutubeDlSubtitleExtractor
import com.example.data.translation.FreeGoogleTranslationProvider
import com.example.data.tts.AndroidSystemTtsProvider
import com.example.domain.model.InputSourceTab
import com.example.domain.model.ResultDisplayMode
import com.example.domain.model.SrtExportMode
import com.example.domain.model.VideoMetadata
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption
import com.example.domain.provider.MediaMuxer
import com.example.domain.provider.PendingMediaMuxer
import com.example.domain.provider.PendingOfflineSttProvider
import com.example.domain.provider.SpeechToTextProvider
import com.example.domain.provider.SubtitleExtractor
import com.example.domain.provider.TranslationProvider
import com.example.domain.provider.TtsProvider
import com.example.ui.state.AppTab
import com.example.ui.state.JobErrorKind
import com.example.ui.state.ProcessingStep
import com.example.ui.state.ProcessingUiState
import com.example.ui.state.ResultUiState
import com.example.ui.state.VietDubUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class VietDubViewModel(
    private val subtitleExtractor: SubtitleExtractor,
    private val speechToTextProvider: SpeechToTextProvider,
    private val translationProvider: TranslationProvider,
    private val ttsProvider: TtsProvider,
    private val mediaMuxer: MediaMuxer,
    private val settingsRepository: SettingsRepository,
    private val srtFileExporter: SrtFileExporter,
) : ViewModel() {

    private val _uiState = MutableStateFlow(VietDubUiState())
    val uiState: StateFlow<VietDubUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    init {
        observeSettings()
        loadAvailableVoices()
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepository.settingsFlow.collect { saved ->
                _uiState.update { state ->
                    state.copy(
                        settings = saved,
                        result = state.result.copy(exportMode = saved.defaultExportMode),
                    )
                }
            }
        }
    }

    private fun loadAvailableVoices() {
        viewModelScope.launch {
            val voices = ttsProvider.listVoices()
            _uiState.update { state ->
                val currentSelected = state.settings.selectedVoiceId
                val validSelected = voices.firstOrNull { it.id == currentSelected && it.isAvailableNow }
                    ?: voices.firstOrNull { it.isAvailableNow }
                    ?: voices.firstOrNull()
                state.copy(
                    availableVoices = voices,
                    settings = if (validSelected != null && validSelected.id != currentSelected) {
                        state.settings.copy(selectedVoiceId = validSelected.id)
                    } else {
                        state.settings
                    }
                )
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(currentTab = tab) }
    }

    fun selectInputTab(inputTab: InputSourceTab) {
        _uiState.update { it.copy(inputTab = inputTab) }
    }

    fun onUrlChanged(value: String) {
        val platform = YouTubeInnerTubeExtractor.detectPlatformLabel(value)
        _uiState.update {
            it.copy(
                urlInput = value,
                detectedPlatform = platform,
                sharedLinkBanner = if (value.isBlank()) null else it.sharedLinkBanner,
            )
        }
    }

    fun onIncomingSharedText(sharedText: String) {
        val extractedUrl = YouTubeInnerTubeExtractor.extractFirstUrl(sharedText) ?: sharedText.trim()
        if (extractedUrl.isBlank()) return
        val platform = YouTubeInnerTubeExtractor.detectPlatformLabel(extractedUrl)
        _uiState.update {
            it.copy(
                currentTab = AppTab.HOME,
                inputTab = InputSourceTab.VIDEO_LINK,
                urlInput = extractedUrl,
                detectedPlatform = platform,
                sharedLinkBanner = if (platform.isNotBlank()) {
                    "Đã nhận liên kết $platform từ menu Chia sẻ Android."
                } else {
                    "Đã nhận liên kết từ ứng dụng khác. Kiểm tra rồi bấm Dịch ngay."
                },
            )
        }
    }

    fun dismissSharedLinkBanner() {
        _uiState.update { it.copy(sharedLinkBanner = null) }
    }

    fun onManualTranscriptChanged(text: String) {
        _uiState.update {
            it.copy(
                manualTranscriptInput = text,
                importedFileName = if (text.isBlank()) null else it.importedFileName,
            )
        }
    }

    fun importSubtitleFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val imported = srtFileExporter.readSubtitleFile(uri)
                _uiState.update {
                    it.copy(
                        inputTab = InputSourceTab.MANUAL_OR_FILE,
                        manualTranscriptInput = imported.content,
                        importedFileName = imported.displayName,
                        snackbarMessage = "Đã nạp tệp ${imported.displayName}. Bấm Dịch để tiếp tục.",
                    )
                }
            } catch (e: VietDubException) {
                _uiState.update { it.copy(snackbarMessage = e.userMessage) }
            }
        }
    }

    fun setSourceLang(langCode: String) {
        viewModelScope.launch { settingsRepository.setSourceLang(langCode) }
    }

    fun setTargetLang(langCode: String) {
        viewModelScope.launch { settingsRepository.setTargetLang(langCode) }
    }

    fun selectVoice(voice: VoiceOption) {
        if (!voice.isAvailableNow) {
            _uiState.update {
                it.copy(
                    snackbarMessage = "${voice.name} thuộc Giai đoạn 2. Hiện bạn có thể dùng giọng hệ thống Android miễn phí."
                )
            }
            return
        }
        viewModelScope.launch { settingsRepository.setSelectedVoiceId(voice.id) }
    }

    fun setDefaultExportMode(mode: SrtExportMode) {
        viewModelScope.launch { settingsRepository.setDefaultExportMode(mode) }
    }

    fun setPreferYoutubeDlForYouTube(prefer: Boolean) {
        viewModelScope.launch { settingsRepository.setPreferYoutubeDlForYouTube(prefer) }
    }

    fun toggleVoicePreview() {
        val state = _uiState.value
        if (state.isPreviewingVoice) {
            ttsProvider.stopPreview()
            _uiState.update { it.copy(isPreviewingVoice = false) }
            return
        }
        val selectedVoice = state.availableVoices.firstOrNull {
            it.id == state.settings.selectedVoiceId && it.isAvailableNow
        } ?: state.availableVoices.firstOrNull { it.isAvailableNow }

        if (selectedVoice == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Máy chưa có giọng đọc tiếng Việt Android TTS. Hãy kiểm tra trong Cài đặt hệ thống.")
            }
            return
        }

        val sample = "Xin chào! Đây là giọng đọc thử của VietDub chạy trực tiếp trên điện thoại Android."
        _uiState.update { it.copy(isPreviewingVoice = true) }
        ttsProvider.previewVoice(selectedVoice, sample) { speaking ->
            _uiState.update { it.copy(isPreviewingVoice = speaking) }
        }
    }

    fun startTranslationJob() {
        val state = _uiState.value
        when (state.inputTab) {
            InputSourceTab.VIDEO_LINK -> startLinkPipeline(state.urlInput)
            InputSourceTab.MANUAL_OR_FILE -> startManualPipeline(state.manualTranscriptInput, state.importedFileName)
        }
    }

    fun retryLastJob() {
        startTranslationJob()
    }

    fun switchToManualFallback() {
        _uiState.update {
            it.copy(
                currentTab = AppTab.HOME,
                inputTab = InputSourceTab.MANUAL_OR_FILE,
            )
        }
    }

    fun cancelActiveJob() {
        if (!_uiState.value.processing.isRunning) return
        subtitleExtractor.cancelActive()
        (translationProvider as? FreeGoogleTranslationProvider)?.cancelActive()
        activeJob?.cancel()
        activeJob = null
        _uiState.update { state ->
            state.copy(
                processing = state.processing.copy(
                    isRunning = false,
                    errorKind = JobErrorKind.CANCELLED,
                    errorTitle = "Đã hủy tiến trình",
                    errorMessage = "Bạn đã dừng xử lý ngang chừng. Không có dữ liệu nào bị lưu dở dang.",
                )
            )
        }
    }

    private fun startLinkPipeline(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Vui lòng dán liên kết video trước khi bắt đầu.") }
            return
        }

        cancelPreviousQuietly()
        val settings = _uiState.value.settings
        val cleanUrl = YouTubeInnerTubeExtractor.extractFirstUrl(trimmed)

        _uiState.update { state ->
            state.copy(
                currentTab = AppTab.PROCESSING,
                processing = ProcessingUiState(
                    isRunning = true,
                    currentStep = ProcessingStep.EXTRACT_SUBTITLES,
                    completedSteps = emptySet(),
                    statusMessage = "Đang kiểm tra liên kết và kết nối mạng điện thoại...",
                    activeExtractorLabel = subtitleExtractor.displayName,
                    sourceSummary = cleanUrl ?: trimmed,
                    translatedCount = 0,
                    totalCount = 0,
                )
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val extracted = subtitleExtractor.extract(
                    url = trimmed,
                    preferredSourceLang = settings.sourceLang,
                    onStatus = { msg ->
                        _uiState.update { s ->
                            s.copy(processing = s.processing.copy(statusMessage = msg))
                        }
                    }
                )

                _uiState.update { s ->
                    s.copy(
                        processing = s.processing.copy(
                            currentStep = ProcessingStep.NORMALIZE_TIMESTAMPS,
                            completedSteps = setOf(ProcessingStep.EXTRACT_SUBTITLES),
                            activeExtractorLabel = extracted.extractorUsed,
                            sourceSummary = extracted.metadata.title,
                            statusMessage = "Đã lấy ${extracted.cues.size} câu phụ đề. Đang chuẩn hóa mốc thời gian...",
                            totalCount = extracted.cues.size,
                        )
                    )
                }

                val effectiveSourceLang = if (settings.sourceLang == "auto") {
                    extracted.metadata.selectedTrackLanguage?.substringBefore("-") ?: "auto"
                } else {
                    settings.sourceLang
                }

                _uiState.update { s ->
                    s.copy(
                        processing = s.processing.copy(
                            currentStep = ProcessingStep.TRANSLATE_CUES,
                            completedSteps = setOf(
                                ProcessingStep.EXTRACT_SUBTITLES,
                                ProcessingStep.NORMALIZE_TIMESTAMPS,
                            ),
                            statusMessage = "Bắt đầu dịch ${extracted.cues.size} câu bằng Google Dịch miễn phí...",
                            translatedCount = 0,
                            totalCount = extracted.cues.size,
                        )
                    )
                }

                val translatedCues = translationProvider.translateCues(
                    cues = extracted.cues,
                    sourceLang = effectiveSourceLang,
                    targetLang = settings.targetLang,
                    onProgress = { done, total, statusMsg ->
                        _uiState.update { s ->
                            s.copy(
                                processing = s.processing.copy(
                                    translatedCount = done,
                                    totalCount = total,
                                    statusMessage = statusMsg,
                                )
                            )
                        }
                    }
                )

                _uiState.update { s ->
                    s.copy(
                        currentTab = AppTab.RESULT,
                        processing = ProcessingUiState(
                            isRunning = false,
                            currentStep = null,
                            completedSteps = ProcessingStep.entries.toSet(),
                            statusMessage = "Hoàn tất dịch ${translatedCues.size} câu phụ đề.",
                            activeExtractorLabel = extracted.extractorUsed,
                            sourceSummary = extracted.metadata.title,
                            translatedCount = translatedCues.size,
                            totalCount = translatedCues.size,
                        ),
                        result = ResultUiState(
                            metadata = extracted.metadata,
                            cues = translatedCues,
                            extractorUsed = extracted.extractorUsed,
                            displayMode = ResultDisplayMode.BILINGUAL,
                            exportMode = s.settings.defaultExportMode,
                        ),
                    )
                }
            } catch (_: CancellationException) {
                // Trạng thái hủy đã được cập nhật trong cancelActiveJob()
            } catch (e: Exception) {
                handlePipelineError(e)
            }
        }
    }

    private fun startManualPipeline(rawContent: String, fileName: String?) {
        if (rawContent.isBlank()) {
            _uiState.update {
                it.copy(snackbarMessage = "Hãy dán bản chép lời hoặc chọn tệp .srt / .vtt trước.")
            }
            return
        }

        cancelPreviousQuietly()
        val settings = _uiState.value.settings
        val title = fileName?.substringBeforeLast('.')?.ifBlank { "Phụ đề cục bộ" } ?: "Bản chép lời dán tay"

        _uiState.update { state ->
            state.copy(
                currentTab = AppTab.PROCESSING,
                processing = ProcessingUiState(
                    isRunning = true,
                    currentStep = ProcessingStep.NORMALIZE_TIMESTAMPS,
                    completedSteps = setOf(ProcessingStep.EXTRACT_SUBTITLES),
                    statusMessage = "Đang phân tích và chuẩn hóa mốc thời gian từ nội dung cục bộ...",
                    activeExtractorLabel = if (fileName != null) "Tệp $fileName" else "Dán bản chép lời",
                    sourceSummary = title,
                )
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val parsedCues = SrtVttParser.parseSubtitleContent(rawContent)
                if (parsedCues.isEmpty()) {
                    throw VietDubException.FileImportError(
                        "Không tách được câu phụ đề nào từ nội dung bạn nhập. Hãy kiểm tra lại định dạng .srt/.vtt hoặc văn bản."
                    )
                }

                _uiState.update { s ->
                    s.copy(
                        processing = s.processing.copy(
                            currentStep = ProcessingStep.TRANSLATE_CUES,
                            completedSteps = setOf(
                                ProcessingStep.EXTRACT_SUBTITLES,
                                ProcessingStep.NORMALIZE_TIMESTAMPS,
                            ),
                            statusMessage = "Đang dịch ${parsedCues.size} câu bằng Google Dịch miễn phí...",
                            translatedCount = 0,
                            totalCount = parsedCues.size,
                        )
                    )
                }

                val translatedCues = translationProvider.translateCues(
                    cues = parsedCues,
                    sourceLang = settings.sourceLang,
                    targetLang = settings.targetLang,
                    onProgress = { done, total, statusMsg ->
                        _uiState.update { s ->
                            s.copy(
                                processing = s.processing.copy(
                                    translatedCount = done,
                                    totalCount = total,
                                    statusMessage = statusMsg,
                                )
                            )
                        }
                    }
                )

                val durationSec = translatedCues.lastOrNull()?.endMs?.div(1000L)
                val metadata = VideoMetadata(
                    sourceUrl = "",
                    videoId = null,
                    title = title,
                    author = if (fileName != null) "Tệp phụ đề cục bộ" else "Nhập thủ công",
                    durationSeconds = durationSec,
                    thumbnailUrl = null,
                    platform = "Tệp / Bản chép lời",
                    selectedTrackLanguage = settings.sourceLang,
                    isAutoGenerated = false,
                )

                _uiState.update { s ->
                    s.copy(
                        currentTab = AppTab.RESULT,
                        processing = ProcessingUiState(
                            isRunning = false,
                            currentStep = null,
                            completedSteps = ProcessingStep.entries.toSet(),
                            statusMessage = "Hoàn tất dịch ${translatedCues.size} câu.",
                            activeExtractorLabel = if (fileName != null) "Tệp $fileName" else "Dán bản chép lời",
                            sourceSummary = title,
                            translatedCount = translatedCues.size,
                            totalCount = translatedCues.size,
                        ),
                        result = ResultUiState(
                            metadata = metadata,
                            cues = translatedCues,
                            extractorUsed = if (fileName != null) "Tệp cục bộ ($fileName)" else "Bản chép lời dán tay",
                            displayMode = ResultDisplayMode.BILINGUAL,
                            exportMode = s.settings.defaultExportMode,
                        ),
                    )
                }
            } catch (_: CancellationException) {
                // Đã xử lý hủy
            } catch (e: Exception) {
                handlePipelineError(e)
            }
        }
    }

    private fun handlePipelineError(error: Throwable) {
        val (kind, title, message, failedVideoTitle) = when (error) {
            is VietDubException.InvalidUrl -> Quad(
                JobErrorKind.INVALID_URL,
                "Liên kết chưa hợp lệ",
                error.userMessage,
                null,
            )
            is VietDubException.NoSubtitlesAvailable -> Quad(
                JobErrorKind.NO_SUBTITLES,
                "Video không có phụ đề sẵn",
                error.userMessage,
                error.videoTitle,
            )
            is VietDubException.NoNetwork -> Quad(
                JobErrorKind.NO_NETWORK,
                "Lỗi kết nối mạng",
                error.userMessage,
                null,
            )
            is VietDubException.RateLimited -> Quad(
                JobErrorKind.RATE_LIMITED,
                "Bị giới hạn tần suất tạm thời",
                error.userMessage,
                null,
            )
            is VietDubException -> Quad(
                JobErrorKind.GENERAL,
                "Không thể hoàn tất",
                error.userMessage,
                null,
            )
            else -> Quad(
                JobErrorKind.GENERAL,
                "Đã xảy ra lỗi không mong muốn",
                error.message ?: "Không thể hoàn tất quá trình xử lý. Vui lòng thử lại.",
                null,
            )
        }

        _uiState.update { state ->
            state.copy(
                processing = state.processing.copy(
                    isRunning = false,
                    errorKind = kind,
                    errorTitle = title,
                    errorMessage = message,
                    lastFailedVideoTitle = failedVideoTitle,
                )
            )
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(result = it.result.copy(searchQuery = query)) }
    }

    fun setResultDisplayMode(mode: ResultDisplayMode) {
        _uiState.update { it.copy(result = it.result.copy(displayMode = mode)) }
    }

    fun setResultExportMode(mode: SrtExportMode) {
        _uiState.update { it.copy(result = it.result.copy(exportMode = mode)) }
    }

    fun getSuggestedExportFileName(): String {
        val result = _uiState.value.result
        val title = result.metadata?.title ?: "vietdub"
        return srtFileExporter.buildSuggestedFileName(title, result.exportMode)
    }

    fun exportSrtToSafUri(uri: Uri) {
        val result = _uiState.value.result
        if (result.cues.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(result = it.result.copy(isExporting = true)) }
            val outcome = srtFileExporter.writeToSafUri(uri, result.cues, result.exportMode)
            outcome.onSuccess { savedName ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false, lastSavedLocation = savedName),
                        snackbarMessage = "Đã lưu tệp phụ đề: $savedName",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false),
                        snackbarMessage = "Lỗi khi lưu tệp .srt: ${err.message ?: "Không ghi được tệp."}",
                    )
                }
            }
        }
    }

    /**
     * Lưu nhanh vào Downloads/VietDub trên Android 10+.
     * Gọi onNeedSafFallback nếu máy chạy Android 9 trở xuống.
     */
    fun quickSaveSrtToDownloads(onNeedSafFallback: (suggestedFileName: String) -> Unit) {
        val result = _uiState.value.result
        if (result.cues.isEmpty()) return
        val title = result.metadata?.title ?: "vietdub"
        viewModelScope.launch {
            _uiState.update { it.copy(result = it.result.copy(isExporting = true)) }
            val mediaStoreResult = srtFileExporter.saveDirectlyToDownloads(title, result.cues, result.exportMode)
            if (mediaStoreResult == null) {
                _uiState.update { it.copy(result = it.result.copy(isExporting = false)) }
                onNeedSafFallback(srtFileExporter.buildSuggestedFileName(title, result.exportMode))
                return@launch
            }
            mediaStoreResult.onSuccess { savedPath ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false, lastSavedLocation = savedPath),
                        snackbarMessage = "Đã lưu vào $savedPath",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false),
                        snackbarMessage = "Không lưu nhanh được (${err.message}). Hãy thử nút Chọn nơi lưu.",
                    )
                }
            }
        }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun getSttStatusName(): String = speechToTextProvider.displayName
    fun getMuxerStatusName(): String = mediaMuxer.displayName
    fun getTranslationProviderName(): String = translationProvider.displayName

    private fun cancelPreviousQuietly() {
        subtitleExtractor.cancelActive()
        (translationProvider as? FreeGoogleTranslationProvider)?.cancelActive()
        activeJob?.cancel()
        activeJob = null
    }

    override fun onCleared() {
        super.onCleared()
        cancelPreviousQuietly()
        ttsProvider.release()
    }

    private data class Quad(
        val kind: JobErrorKind,
        val title: String,
        val message: String,
        val failedVideoTitle: String?,
    )

    companion object {
        fun provideFactory(appContext: Context): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val context = appContext.applicationContext
                    val httpClient = OkHttpClient.Builder()
                        .connectTimeout(20, TimeUnit.SECONDS)
                        .readTimeout(30, TimeUnit.SECONDS)
                        .writeTimeout(20, TimeUnit.SECONDS)
                        .followRedirects(true)
                        .build()

                    val settingsRepo = SettingsRepository(context)
                    var preferYtDlpCache = false
                    val innerTube = YouTubeInnerTubeExtractor(httpClient)
                    val ytDlp = YoutubeDlSubtitleExtractor(context, httpClient)
                    val compositeExtractor = CompositeSubtitleExtractor(
                        appContext = context,
                        innerTubeExtractor = innerTube,
                        youtubeDlExtractor = ytDlp,
                        preferYoutubeDlForYouTubeProvider = { preferYtDlpCache },
                    )
                    val vm = VietDubViewModel(
                        subtitleExtractor = compositeExtractor,
                        speechToTextProvider = PendingOfflineSttProvider(),
                        translationProvider = FreeGoogleTranslationProvider(httpClient),
                        ttsProvider = AndroidSystemTtsProvider(context),
                        mediaMuxer = PendingMediaMuxer(),
                        settingsRepository = settingsRepo,
                        srtFileExporter = SrtFileExporter(context),
                    )
                    vm.viewModelScope.launch {
                        settingsRepo.settingsFlow.collect { preferYtDlpCache = it.preferYoutubeDlForYouTube }
                    }
                    return vm as T
                }
            }
        }
    }
}
