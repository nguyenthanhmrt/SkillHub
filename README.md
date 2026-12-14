# SkillHub

Ứng dụng Android (Kotlin + Jetpack Compose) và Web app tra cứu **Agent Skills (`SKILL.md`)** chia sẻ trên mọi nền tảng AI (Claude Code, OpenAI Codex, Gemini CLI, Antigravity, AntiGem, Cursor, GitHub Copilot, OpenCode, Windsurf…).

- **Người tạo:** Nguyễn Thanh MRT
- **Chỉ mục đóng gói sẵn:** 10.026 skill từ 288 repo GitHub (kèm lượt cài từ `skills.sh`, ngày phát hành thực từ lịch sử git, phân loại 12 nhóm, 10 chức năng, gộp skill trùng và quét cảnh báo an toàn).

## Tính năng chính
- **Tìm kiếm thông minh:** hiểu tiếng Việt có/không dấu, từ đồng nghĩa/viết tắt, tự sửa lỗi gõ, đoán nhóm/chức năng, gợi ý tự hoàn thành, hỗ trợ tìm theo tên GitHub (`@username`, `owner/repo` hoặc dán URL GitHub), và **Hỏi AI chọn skill** bằng câu tự nhiên.
- **Tổng hợp & Tìm Repo:** thống kê theo từng repo, phân bố nhóm skill, tìm repo trên GitHub theo từ khoá hoặc theo tên người dùng/tổ chức GitHub, quét và thêm repo bất kỳ vào chỉ mục.
- **Tóm tắt bằng AI miễn phí (Pollinations.ai):** tóm tắt nhanh `SKILL.md` hoặc cả repo theo ngôn ngữ đang chọn, hỗ trợ key tuỳ chọn.
- **Dịch đa ngôn ngữ offline (Google ML Kit):** hỗ trợ 14 ngôn ngữ cho giao diện và dịch tự động mô tả + `SKILL.md`.
- **Giao diện tuỳ chỉnh + Kính lỏng (Liquid Glass):** 4 chế độ (Kính lỏng, Tối, Sáng, AMOLED), 6 hình nền, 6 màu nhấn, chỉnh độ mờ/độ đục/viền sáng/bo góc/cỡ chữ.
- **Tích hợp AntiGem:** gửi yêu cầu kèm lệnh `git sparse-checkout` sang AntiGem để cài toàn cục hoặc theo dự án, đồng bộ danh sách đã cài qua deep link `skillhub://installed`.
- **Tự động cập nhật APK:** tự kiểm tra bản mới từ GitHub Releases (có nút kiểm tra trong Cài đặt), tải và mở trình cài đặt trực tiếp trong app.
- **Tìm mở rộng qua Google / GitHub / skills.sh** khi thư viện chưa có.

## Cài đặt
- **Android:** tải file `SkillHub-v*.apk` mới nhất ở mục [Releases](https://github.com/nguyenthanhmrt/SkillHub/releases) (hỗ trợ `arm64-v8a`, Android 8.0+).
- **Web:** mở `web/index.html` qua máy chủ tĩnh (hoặc GitHub Pages).

## Cấu trúc dự án
- `app/` — Ứng dụng Android (Kotlin + Jetpack Compose + Haze + ML Kit Translate).
- `web/` — Phiên bản web một file (`index.html`) + chỉ mục `skills.json`.
- `tools/` — Script quét chỉ mục (`build_index2.py`) và luật phân loại (`rules.json`).
