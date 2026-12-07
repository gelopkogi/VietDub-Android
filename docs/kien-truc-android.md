# Kiến trúc ứng dụng VietDub Android

## 1. Mục tiêu và nguyên tắc vận hành on-device

**VietDub Android** là ứng dụng cá nhân hỗ trợ trích xuất phụ đề, dịch sang tiếng Việt và (ở các giai đoạn tiếp theo) lồng tiếng video trực tiếp ngay trên điện thoại Android.

- **100% chạy trực tiếp bằng mạng của máy (Wi-Fi / 4G):** Mọi yêu cầu lấy phụ đề và dịch thuật đi thẳng từ thiết bị người dùng, không qua máy chủ trung gian nhằm tránh lỗi chặn IP trung tâm dữ liệu ("xác minh không phải robot" trên YouTube).
- **Miễn phí mặc định, không yêu cầu API key:** Cài ứng dụng và dán liên kết (hoặc chia sẻ từ YouTube/TikTok) là chạy ngay bằng Google Dịch miễn phí và giọng đọc Android TTS. Các dịch vụ trả phí chỉ là tùy chọn nâng cao ở Giai đoạn 5.
- **Riêng tư & trung thực:** Không thu thập dữ liệu người dùng, không theo dõi, không ghi log thông tin nhạy cảm, không hiển thị tiến trình giả.

---

## 2. Luồng xử lý trên máy (Giai đoạn 1 → Giai đoạn 5)

```text
[Liên kết video / Chia sẻ ACTION_SEND]  hoặc  [Dán bản chép lời / Chọn .srt, .vtt]
                    │
                    ▼
        1. SubtitleExtractor (GĐ1)
           ├── YouTube InnerTube API (OkHttp trực tiếp — ưu tiên cho YouTube)
           └── youtubedl-android (yt-dlp cục bộ — dự phòng YouTube & mạng xã hội)
                    │  (Nếu không có phụ đề → báo rõ, hẹn SpeechToTextProvider ở GĐ4)
                    ▼
        2. Chuẩn hóa mốc thời gian (SrtVttParser)
           └── Làm sạch thẻ HTML/VTT, gộp trùng cuộn dòng, giữ nguyên startMs/endMs
                    │
                    ▼
        3. TranslationProvider (GĐ1)
           └── FreeGoogleTranslationProvider (dịch theo lô + đánh dấu dòng an toàn
               để giữ chuẩn từng mốc thời gian; dự phòng dịch lẻ nếu lệch số câu)
                    │
                    ▼
        4. Hiển thị & Xuất kết quả (GĐ1)
           ├── Bảng song ngữ (Câu gốc + Tiếng Việt) / Chỉ tiếng Việt + Tìm kiếm
           └── Xuất .srt (Tiếng Việt / Song ngữ) qua SAF (CreateDocument) hoặc MediaStore
                    │
       ┌────────────┴─────────────────────────────────────────────┐
       ▼ (GĐ2 & GĐ3)                                              ▼ (GĐ4 & GĐ5)
  TtsProvider + MediaMuxer                               SpeechToTextProvider (Whisper offline)
  • Android TTS & giọng miễn phí trực tuyến              • Sửa từng câu & tạo lại giọng riêng
  • Ghép MP4, 2 thanh âm lượng & auto-ducking            • Tuỳ chọn API key lưu cục bộ an toàn
```

---

## 3. Kiến trúc 5 khối thay thế được (Plugin Interfaces)

Mọi nghiệp vụ cốt lõi được tách thành 5 giao diện độc lập trong gói `domain/provider`:

| Khối giao diện | Vai trò | Triển khai Giai đoạn 1 | Mở rộng GĐ2–GĐ5 |
|---|---|---|---|
| `SubtitleExtractor` | Lấy thông tin video & danh sách câu phụ đề có mốc thời gian | `CompositeSubtitleExtractor` (`YouTubeInnerTubeExtractor` + `YoutubeDlSubtitleExtractor`) | Giữ nguyên, bổ sung tải stream video/audio ở GĐ2 |
| `SpeechToTextProvider` | Nhận dạng giọng nói khi video không có phụ đề | `PendingOfflineSttProvider` (báo rõ chưa kích hoạt, hẹn GĐ4) | `WhisperCppSttProvider` chạy offline trên máy |
| `TranslationProvider` | Dịch danh sách câu giữ đúng thứ tự và mốc thời gian | `FreeGoogleTranslationProvider` (Google Dịch miễn phí theo lô) | Google Cloud Translation, DeepL (tuỳ chọn GĐ5) |
| `TtsProvider` | Liệt kê giọng đọc, nghe thử, và xuất âm thanh từng câu | `AndroidSystemTtsProvider` (nghe thử giọng hệ thống Android) | Xuất tệp âm thanh + giọng trực tuyến miễn phí Nam Minh / Hoài My |
| `MediaMuxer` | Ghép video gốc, âm gốc và giọng lồng tiếng (ducking) | `PendingMediaMuxer` (hẹn GĐ2–GĐ3) | `FFmpegKit` / `Media3` Transformer |

---

## 4. Thư viện và thành phần Android sử dụng

- **Giao diện:** Jetpack Compose + Material 3 (phong cách tối giản phẳng tonal flat, phông chữ `Space Grotesk` và `JetBrains Mono` đóng gói cục bộ).
- **Bất đồng bộ & trạng thái:** Kotlin Coroutines, `StateFlow`, `ViewModel` theo mô hình MVVM.
- **Mạng:** `OkHttp` (gọi trực tiếp YouTube InnerTube API và Google Dịch miễn phí).
- **Trích xuất đa nền tảng:** `io.github.junkfood02.youtubedl-android:library` (`0.18.1`) chạy `yt-dlp` cục bộ trong tiến trình thiết bị.
- **Lưu trữ cài đặt cục bộ:** `Jetpack DataStore Preferences` (ngôn ngữ nguồn/đích, giọng đọc ưu tiên, định dạng xuất `.srt`).
- **Tệp & ảnh thu nhỏ:** `Storage Access Framework` (`OpenDocument`, `CreateDocument`), `MediaStore` (lưu thẳng vào `Downloads/VietDub` không cần xin quyền bộ nhớ rộng), `Coil` hiển thị ảnh thu nhỏ video.
- **Nghe thử giọng:** `android.speech.tts.TextToSpeech` tích hợp sẵn của Android.

---

## 5. Giới hạn kỹ thuật thực tế trên điện thoại Android

1. **Thay đổi từ YouTube và mạng xã hội:** Cấu trúc InnerTube và trang web có thể thay đổi theo thời gian; vì vậy ứng dụng kết hợp 2 lớp (InnerTube trực tiếp + `youtubedl-android` dự phòng) và có sẵn tab dự phòng dán bản chép lời hoặc mở tệp `.srt/.vtt`.
2. **Giới hạn tần suất (Rate Limit) của dịch vụ miễn phí:** Google Dịch miễn phí có thể trả về HTTP `429` nếu gửi yêu cầu quá dày với video rất dài. Ứng dụng gom lô hợp lý (~1.400 ký tự/lô), giãn nhịp ngắn giữa các lô, hỗ trợ nút **Hủy** tức thì và thông báo lỗi rõ ràng bằng tiếng Việt.
3. **Phụ đề tự động (Auto-caption) dạng cuộn dòng:** Một số video chỉ có phụ đề tự động với các mốc chồng lặp nhau; bộ phân tích VTT/XML sẽ lọc trùng và chuẩn hóa mốc thời gian để câu dịch dễ đọc hơn.
4. **Hiệu năng khởi chạy `youtubedl-android`:** Lần đầu giải nén môi trường Python nội bộ mất vài giây và tăng dung lượng APK (~40–60MB tùy kiến trúc ABI); với link YouTube chuẩn, luồng InnerTube trực tiếp sẽ chạy trước để phản hồi nhanh trong 1–2 giây mà không cần khởi động Python.
5. **Bản quyền & điều khoản nền tảng:** Ứng dụng chỉ phục vụ nhu cầu học tập/cá nhân của người dùng trên thiết bị riêng, hiển thị nhắc nhở ngắn gọn về quyền sở hữu nội dung và điều khoản nền tảng mà không chặn thao tác.
