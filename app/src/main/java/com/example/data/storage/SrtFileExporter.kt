package com.example.data.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.data.subtitle.SrtVttParser
import com.example.domain.model.SrtExportMode
import com.example.domain.model.SubtitleCue
import com.example.domain.model.VietDubException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.Normalizer

data class ImportedSubtitleFile(
    val displayName: String,
    val content: String,
)

/**
 * Hỗ trợ xuất/lưu tệp .srt qua Storage Access Framework (CreateDocument) hoặc MediaStore Downloads
 * và mở tệp .srt/.vtt cục bộ không cần xin quyền bộ nhớ rộng.
 */
class SrtFileExporter(private val appContext: Context) {

    fun buildSuggestedFileName(title: String, mode: SrtExportMode): String {
        val suffix = if (mode == SrtExportMode.BILINGUAL) "song-ngu" else "vi"
        val normalized = Normalizer.normalize(title, Normalizer.Form.NFD)
            .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .replace('đ', 'd')
            .replace('Đ', 'D')
            .replace(Regex("""[^A-Za-z0-9]+"""), "_")
            .trim('_')
            .take(42)
            .ifBlank { "vietdub_phude" }
        return "${normalized}_${suffix}.srt"
    }

    suspend fun writeToSafUri(
        uri: Uri,
        cues: List<SubtitleCue>,
        mode: SrtExportMode,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val srtContent = SrtVttParser.formatToSrt(cues, mode)
            appContext.contentResolver.openOutputStream(uri)?.use { stream ->
                stream.write(srtContent.toByteArray(Charsets.UTF_8))
                stream.flush()
            } ?: throw IOException("Không mở được luồng ghi tệp tại vị trí đã chọn.")
            queryDisplayName(uri) ?: "tệp .srt đã chọn"
        }
    }

    /**
     * Lưu trực tiếp vào thư mục Downloads/VietDub qua MediaStore trên Android 10+ (không cần quyền lưu trữ).
     * Trả về null nếu máy chạy Android 9 trở xuống để UI tự chuyển sang SAF CreateDocument.
     */
    suspend fun saveDirectlyToDownloads(
        title: String,
        cues: List<SubtitleCue>,
        mode: SrtExportMode,
    ): Result<String>? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext null
        }

        runCatching {
            val fileName = buildSuggestedFileName(title, mode)
            val srtContent = SrtVttParser.formatToSrt(cues, mode)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-subrip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/VietDub")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val resolver = appContext.contentResolver
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Không tạo được tệp mới trong thư mục Downloads/VietDub.")

            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    out.write(srtContent.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: throw IOException("Không ghi được nội dung vào tệp .srt.")

                val completed = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(itemUri, completed, null, null)
                "Downloads/VietDub/$fileName"
            } catch (e: Exception) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw e
            }
        }
    }

    suspend fun readSubtitleFile(uri: Uri): ImportedSubtitleFile = withContext(Dispatchers.IO) {
        try {
            val displayName = queryDisplayName(uri) ?: "phu_de.srt"
            val text = appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            } ?: throw VietDubException.FileImportError("Không đọc được tệp phụ đề đã chọn.")

            if (text.isBlank()) {
                throw VietDubException.FileImportError("Tệp \"$displayName\" không có nội dung.")
            }
            ImportedSubtitleFile(displayName = displayName, content = text)
        } catch (e: VietDubException) {
            throw e
        } catch (e: Exception) {
            throw VietDubException.FileImportError("Không mở được tệp phụ đề. Hãy thử chọn tệp .srt hoặc .vtt hợp lệ.", e)
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }
}
