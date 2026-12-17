# PC Monitor — app Android (4.0+) hiển thị thông tin Ubuntu qua cáp USB

App gốc (Java, không thư viện ngoài, APK ~50 KB). Lấy dữ liệu từ service `sysinfo_server.py` chạy trên Ubuntu
(cổng 8082) qua **USB tethering**: tìm PC bằng `GET /api/stats`, sau đó giữ một kết nối WebSocket `ws://PC:8082/ws`,
service tự đẩy JSON xuống mỗi giây. Nếu service không có `/ws` (bản cũ) thì app gọi `GET /api/stats` mỗi giây,
và cứ 60 giây thử lại WebSocket.

## Dùng
1. Ubuntu: chạy `sysinfo_server.py` (cổng 8082).
2. Điện thoại: cài `PCMonitor.apk` (bật *Cài đặt → Bảo mật → Nguồn không xác định*), hoặc
   `adb install -r PCMonitor.apk`.
3. Một lần duy nhất: *Settings → Accessibility → PC Monitor - tự bật chia sẻ USB* → bật.
4. (2.5) Nhấn giữ dashboard → "Cho phép tự tắt màn hình" → Kích hoạt (quyền quản trị thiết bị, chỉ để tắt màn hình).
5. Cắm cáp. Từ đó trở đi không cần thao tác gì.

## Tự động (bản 1.2)
- PC bật lên / cắm cáp → điện thoại sáng màn hình, mở dashboard (hiện cả trên màn hình khoá),
  tự bật **USB tethering**, tự tìm PC.
  Nhận biết PC bật bằng `USB_STATE` (cắm lại cáp) hoặc (2.3) `ACTION_POWER_CONNECTED` khi USB đang nối với máy tính,
  vì PC tắt mà cổng USB vẫn cấp điện thì điện thoại không thấy rút cáp, chỉ thấy mất rồi có nguồn sạc.
- Điện thoại khởi động lại → tự mở dashboard.
- (2.6) Tắt PC → service báo `poweroff` qua WebSocket → tắt màn hình, thoát app ngay.
- (2.5) 10 phút không nhận được dữ liệu (PC mất điện / ngủ / service dừng) → tắt màn hình, thoát app.
  **[Deprecated]** Sau đó mỗi phút hỏi lại PC; PC trả lời thì tự mở lại dashboard.
- Rút cáp / PC tắt quá 90 giây → thôi giữ màn hình sáng, màn hình tự tắt theo thời gian chờ của máy.
- (2.2) Đang cắm PC, tethering "bật" mà 40 giây không có dữ liệu (đường truyền chết, ví dụ PC tắt mà cổng USB
  vẫn cấp điện) → tự tắt rồi bật lại tethering, giống rút cắm cáp. Không được thì thử lại, giãn dần tới 10 phút.

Vì sao cần Trợ năng: trên Android 5 (Kyocera KYV37) cả app thường lẫn `adb shell` đều không có
quyền `MANAGE_USB` để bật chia sẻ USB; chỉ app Cài đặt của hệ thống làm được. Dịch vụ Trợ năng
`TetherClicker` chỉ bấm công tắc "USB tethering" khi chính app yêu cầu (tối đa 15 giây, chỉ trong
gói `com.android.settings`). Nếu đổi ngôn ngữ máy, thêm nhãn mới vào `LABELS` trong `TetherClicker.java`.

Lưu ý: app sẽ bật chia sẻ USB khi cắm vào **bất kỳ** máy tính nào. Khi chia sẻ USB bật, máy Kyocera
này tắt adb qua USB. Dùng adb qua mạng `192.168.42.129:5555` thay thế (xem phần Build).

App tự tìm PC: thử IP lần trước, sau đó bảng ARP của điện thoại, rồi quét subnet của `rndis0/usb0`
(cũng quét Wi-Fi nếu PC và điện thoại chung mạng). Cắm lại cáp mà IP đổi thì app tự dò lại.

- **Nhấn giữ màn hình**: nhập IP:cổng thủ công, `:cổng` để tự dò với cổng khác 8082, hoặc chuyển về *Tự động*.
- Màn hình luôn sáng khi đang cắm PC hoặc vừa nhận dữ liệu. Xoay ngang để thấy CPU/RAM/GPU trên cùng một hàng.
- Hiển thị (toàn màn hình, ẩn thanh điều hướng): CPU (%, nhiệt độ, xung, từng luồng, biểu đồ 90 giây),
  RAM/swap/uptime, GPU NVIDIA (%, nhiệt, công suất, VRAM, quạt), mạng (trái: tổng mọi card mạng, ↓/↑ + biểu đồ 90 giây),
  thời tiết Open-Meteo + giờ và ngày của PC (phải), có nút ↻ làm mới thời tiết (PC gọi Open-Meteo ngay).

## Build lại từ mã nguồn (trên Ubuntu, không cần Android Studio)
```bash
sudo apt install openjdk-17-jdk aapt dalvik-exchange apksigner zipalign android-sdk-platform-23
./build.sh        # -> PCMonitor.apk
```
Lần đầu build sẽ tạo `debug.keystore`. Giữ file này (và sao lưu riêng, vì nó **không** được đưa lên git)
để các bản sau cài đè được lên bản cũ.

Cập nhật khi tethering đang bật: `./deploy.sh` (hoặc `./deploy.sh --build`) cài qua adb mạng `192.168.42.129:5555`.
Sau mỗi lần **điện thoại** khởi động lại phải bật lại adb mạng một lần: chạy `adb wait-for-device && adb tcpip 5555`,
tắt USB tethering trên điện thoại, rồi mở lại app (app tự bật lại tethering).
