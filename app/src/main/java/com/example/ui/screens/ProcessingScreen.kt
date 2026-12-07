package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.TonalFlatCard
import com.example.ui.state.JobErrorKind
import com.example.ui.state.ProcessingStep
import com.example.ui.state.ProcessingUiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBg
import com.example.ui.theme.VietDubBorder
import com.example.ui.theme.VietDubBorderActive
import com.example.ui.theme.VietDubCyan
import com.example.ui.theme.VietDubDanger
import com.example.ui.theme.VietDubOnAccent
import com.example.ui.theme.VietDubOnDanger
import com.example.ui.theme.VietDubSelected
import com.example.ui.theme.VietDubSurface
import com.example.ui.theme.VietDubSurface2
import com.example.ui.theme.VietDubTextMuted
import com.example.ui.theme.VietDubTextPrimary
import com.example.ui.theme.VietDubTextSecondary
import com.example.ui.theme.VietDubWarning

@Composable
fun ProcessingScreen(
    processing: ProcessingUiState,
    hasResult: Boolean,
    onCancelJob: () -> Unit,
    onRetryJob: () -> Unit,
    onSwitchToManualFallback: () -> Unit,
    onGoToHome: () -> Unit,
    onGoToResult: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VietDubBg),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Đang xử lý",
                        style = MaterialTheme.typography.headlineMedium,
                        color = VietDubTextPrimary,
                    )
                    Text(
                        text = "Tiến trình thực tế chạy trực tiếp trên điện thoại",
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubTextSecondary,
                    )
                }

                val badgeText = when {
                    processing.isRunning -> "Đang chạy"
                    processing.hasError -> "Tạm dừng"
                    processing.completedSteps.size == ProcessingStep.entries.size -> "Hoàn tất"
                    else -> "Chờ lệnh"
                }
                val badgeColor = when {
                    processing.isRunning -> VietDubCyan
                    processing.hasError -> VietDubDanger
                    processing.completedSteps.size == ProcessingStep.entries.size -> VietDubAccent
                    else -> VietDubTextSecondary
                }
                StatusPill(
                    text = badgeText,
                    containerColor = VietDubSurface2,
                    contentColor = badgeColor,
                )
            }

            if (!processing.isRunning && !processing.hasError && processing.completedSteps.isEmpty()) {
                // Trạng thái trống khi chưa có tiến trình nào
                TonalFlatCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.HourglassTop,
                            contentDescription = null,
                            tint = VietDubTextMuted,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "Chưa có tiến trình nào đang chạy",
                            style = MaterialTheme.typography.titleMedium,
                            color = VietDubTextPrimary,
                        )
                        Text(
                            text = "Hãy dán liên kết video hoặc mở tệp phụ đề ở Trang chủ để bắt đầu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextSecondary,
                        )
                        OutlinedButton(
                            onClick = onGoToHome,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("processing_go_home_button"),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, VietDubBorderActive),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = VietDubSurface2,
                                contentColor = VietDubAccent,
                            ),
                        ) {
                            Text("Về Trang chủ")
                        }
                    }
                }
            } else {
                // Thông tin nguồn đang xử lý & số câu thực tế
                TonalFlatCard {
                    if (processing.sourceSummary.isNotBlank()) {
                        Text(
                            text = processing.sourceSummary,
                            style = MaterialTheme.typography.titleMedium,
                            color = VietDubTextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (processing.activeExtractorLabel.isNotBlank()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusPill(
                                text = processing.activeExtractorLabel,
                                containerColor = VietDubSurface2,
                                contentColor = VietDubCyan,
                            )
                            if (processing.totalCount > 0) {
                                Text(
                                    text = "${processing.translatedCount} / ${processing.totalCount} câu",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                    ),
                                    color = VietDubAccent,
                                )
                            }
                        }
                    }

                    // Thanh tiến trình thật (determinate — không animation lặp vô hạn)
                    val realProgress = processing.progressFraction ?: when (processing.currentStep) {
                        ProcessingStep.EXTRACT_SUBTITLES -> 0.12f
                        ProcessingStep.NORMALIZE_TIMESTAMPS -> 0.28f
                        ProcessingStep.TRANSLATE_CUES -> 0.35f
                        null -> if (processing.completedSteps.size == ProcessingStep.entries.size) 1f else 0f
                    }

                    LinearProgressIndicator(
                        progress = { realProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = if (processing.hasError) VietDubDanger else VietDubAccent,
                        trackColor = VietDubSurface2,
                    )

                    Text(
                        text = processing.statusMessage.ifBlank { "Đang chuẩn bị..." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = VietDubTextSecondary,
                    )
                }

                // Danh sách 3 bước thực tế
                TonalFlatCard {
                    SectionHeader(
                        title = "Các bước xử lý Giai đoạn 1",
                        subtitle = "Cập nhật trực tiếp theo kết quả từng bước",
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ProcessingStep.entries.forEach { step ->
                            val isDone = step in processing.completedSteps
                            val isActive = processing.isRunning && processing.currentStep == step
                            StepRow(
                                step = step,
                                isDone = isDone,
                                isActive = isActive,
                                isFailed = processing.hasError && processing.currentStep == step,
                            )
                        }
                    }
                }

                // Nút Hủy khi đang chạy
                if (processing.isRunning) {
                    Button(
                        onClick = onCancelJob,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("cancel_job_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VietDubDanger,
                            contentColor = VietDubOnDanger,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cancel,
                            contentDescription = stringResource(R.string.cd_cancel_job),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Hủy tiến trình", style = MaterialTheme.typography.labelLarge)
                    }
                }

                // Khối báo lỗi tiếng Việt rõ ràng + hành động khắc phục cụ thể
                if (processing.hasError) {
                    ErrorRecoveryCard(
                        processing = processing,
                        onRetryJob = onRetryJob,
                        onSwitchToManualFallback = onSwitchToManualFallback,
                        onGoToHome = onGoToHome,
                    )
                }

                // Nút xem kết quả nếu đã xong
                if (!processing.isRunning && !processing.hasError && hasResult) {
                    Button(
                        onClick = onGoToResult,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("open_result_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VietDubAccent,
                            contentColor = VietDubOnAccent,
                        ),
                    ) {
                        Text("Xem bảng phụ đề song ngữ", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun StepRow(
    step: ProcessingStep,
    isDone: Boolean,
    isActive: Boolean,
    isFailed: Boolean,
) {
    val bgColor = when {
        isActive -> VietDubSelected
        isDone -> VietDubSurface2
        else -> VietDubSurface
    }
    val borderColor = when {
        isFailed -> VietDubDanger
        isActive -> VietDubBorderActive
        else -> VietDubBorder
    }
    val badgeBg = when {
        isFailed -> VietDubDanger
        isDone -> VietDubAccent
        isActive -> VietDubCyan
        else -> VietDubSurface2
    }
    val badgeContent = when {
        isFailed -> VietDubOnDanger
        isDone -> VietDubOnAccent
        isActive -> VietDubBg
        else -> VietDubTextMuted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center,
        ) {
            if (isDone) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = badgeContent,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Text(
                    text = step.stepNumber.toString(),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                    ),
                    color = badgeContent,
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = step.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (isActive || isDone) VietDubTextPrimary else VietDubTextSecondary,
            )
            val sub = when {
                isFailed -> "Dừng do lỗi ở bước này"
                isDone -> "Đã hoàn tất"
                isActive -> "Đang thực hiện..."
                else -> "Đang chờ"
            }
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    isFailed -> VietDubDanger
                    isDone -> VietDubAccent
                    isActive -> VietDubCyan
                    else -> VietDubTextMuted
                },
            )
        }
    }
}

@Composable
private fun ErrorRecoveryCard(
    processing: ProcessingUiState,
    onRetryJob: () -> Unit,
    onSwitchToManualFallback: () -> Unit,
    onGoToHome: () -> Unit,
) {
    val icon = when (processing.errorKind) {
        JobErrorKind.NO_SUBTITLES -> Icons.Default.SubtitlesOff
        JobErrorKind.NO_NETWORK -> Icons.Default.WifiOff
        else -> Icons.Default.ErrorOutline
    }
    val accentColor = if (processing.errorKind == JobErrorKind.NO_SUBTITLES || processing.errorKind == JobErrorKind.RATE_LIMITED) {
        VietDubWarning
    } else {
        VietDubDanger
    }

    TonalFlatCard(
        containerColor = VietDubSurface,
        borderColor = accentColor,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = processing.errorTitle,
                style = MaterialTheme.typography.titleMedium,
                color = accentColor,
            )
        }

        Text(
            text = processing.errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = VietDubTextPrimary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (processing.errorKind == JobErrorKind.NO_SUBTITLES) {
                Button(
                    onClick = onSwitchToManualFallback,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("switch_to_manual_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubAccent,
                        contentColor = VietDubOnAccent,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Dán bản chép lời / .srt")
                }
            } else {
                Button(
                    onClick = onRetryJob,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("retry_job_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubAccent,
                        contentColor = VietDubOnAccent,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Thử lại")
                }
            }

            OutlinedButton(
                onClick = onGoToHome,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("error_back_home_button"),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, VietDubBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubTextPrimary,
                ),
            ) {
                Text("Sửa nguồn")
            }
        }
    }
}
