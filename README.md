# Trợ Lý Cá Nhân

App Android trợ lý công việc và cuộc sống bằng giọng nói, dùng Gemini làm bộ não.

- Nói chuyện trực tiếp với trợ lý (Gemini Live); trợ lý trả lời bằng giọng nói và hiện thông tin lên màn hình.
- Tự ghi âm cuộc gọi qua micro (dịch vụ trợ năng), chép lời và rút ra việc cần làm, lịch hẹn, cam kết, thông tin.
- Lưu tin nhắn đến qua thông báo (Zalo, Messenger, SMS, email).
- Tra mã căn trên mặt bằng dự án (nhà thầu, trạng thái, bảo hành, liên hệ), dữ liệu lấy từ kho riêng tư bằng mã chỉ đọc, dùng được khi mất mạng. `tools/xuat_mat_bang.py` tạo tệp dữ liệu; không lưu dữ liệu dự án trong kho công khai này.
- Ghi chú bằng giọng nói, tổng hợp cuối ngày.
- Dữ liệu lưu trên máy (SQLite). Nội dung chỉ gửi tới Gemini khi cần xử lý.

Build: đẩy lên nhánh `main`, GitHub Actions tạo `TroLyCaNhan.apk` trong mục Releases.
Yêu cầu Android 12 trở lên.
