# DashboardPC: màn hình theo dõi PC trên điện thoại cũ

Một chiếc điện thoại Android cũ cắm cáp USB vào PC Ubuntu, dùng làm màn hình phụ
hiển thị CPU, RAM, GPU, mạng, thời tiết, giờ và ngày. Hệ thống được thiết kế để **bật PC là mọi thứ
tự lên**, không cần chạm vào điện thoại.

```
 PC Ubuntu (tungnd-home-pc)                         Điện thoại Kyocera KYV37 (Android 5.1.1)
 ┌──────────────────────────────┐   cáp USB        ┌──────────────────────────────┐
 │ systemd --user: sysinfo      │   (USB tethering │ App "PC Monitor" (Java,      │
 │ sysinfo_server.py :8082      │◄── RNDIS) ──────►│  vẽ Canvas, không thư viện)  │
 │  WS /ws, GET /api/stats      │  192.168.42.71   │  WebSocket: nhận JSON mỗi giây│
 │                              │  ◄── 192.168.42.129                             │
 │ Internet vẫn đi qua Wi-Fi    │                  │ Trợ năng TetherClicker:      │
 │ (dispatcher NetworkManager)  │                  │  tự bật "USB tethering"      │
 └──────────────┬───────────────┘                  └──────────────────────────────┘
                │ mỗi 15 phút
                ▼
        api.open-meteo.com (thời tiết TP. Hồ Chí Minh)
```

## Cấu trúc thư mục

| Đường dẫn | Vai trò |
|---|---|
| `sysinfo_server.py` | Service API trên PC (Python 3, chỉ dùng thư viện chuẩn) |
| `90-usb-tether-no-default` | Script dispatcher của NetworkManager: mạng USB không được làm đường internet |
| `PCMonitor-src/sysinfo-android/` | Mã nguồn app Android, `build.sh`, `deploy.sh`, `debug.keystore` (không đưa lên git), `PCMonitor.apk` (xem [README của app](PCMonitor-src/sysinfo-android/README.md)) |
| `~/.config/systemd/user/sysinfo.service` | Service systemd (ngoài thư mục dự án) để chạy `sysinfo_server.py` khi bật PC |
| `/etc/NetworkManager/dispatcher.d/90-usb-tether-no-default` | Bản đã cài của script dispatcher (giống file trong thư mục) |

## Chuyện gì xảy ra khi bật PC

1. **PC khởi động**: systemd user manager chạy ngay khi boot (tài khoản đã bật *linger*), khởi động
   `sysinfo.service` → API lắng nghe `0.0.0.0:8082`. Luồng thời tiết lấy dữ liệu Open-Meteo
   (mạng chưa sẵn sàng thì thử lại mỗi 60 giây).
2. **Cổng USB có host**: bộ thu `AutoStart` của app đánh thức màn hình và mở dashboard (hiện được cả trên màn hình khoá)
   khi gặp một trong hai tín hiệu:
   - `USB_STATE`: cáp được cắm lại sau khi đã rút quá 3 giây.
   - `ACTION_POWER_CONNECTED` (app 2.3) khi USB đang `connected`. Nếu PC tắt mà cổng USB vẫn cấp điện thì điện thoại
     **không thấy rút cáp** (USB_STATE giữ nguyên, vẫn RNDIS). Nó chỉ thấy mất nguồn sạc lúc PC tắt và có nguồn lại lúc
     PC bật (log ngày 07/12/2026: 00:06:03 và 18:23:48). Vì vậy app 2.2 không tự mở khi người dùng đã thoát app
     trước khi tắt PC. Cắm cục sạc tường thì USB không `connected`, nên app không bị mở nhầm.
3. **Tự bật chia sẻ USB**: dashboard thấy đang cắm PC mà USB chưa ở chế độ RNDIS. Sau 1,5 giây nó mở
   *Settings → Tethering*; dịch vụ Trợ năng `TetherClicker` bấm công tắc "USB tethering" rồi đưa dashboard trở lại.
   Nếu tethering tắt lại, ví dụ khi PC reset cổng USB lúc khởi động, app tự thử lại mỗi 30 giây cho tới khi bật được.
   Một lần cắm mới (đã rút quá 3 giây) thì thử ngay, không phải chờ.
   - **Tethering "bật" nhưng đường truyền chết** (app 2.2): PC tắt mà cổng USB vẫn cấp điện thì điện thoại giữ nguyên
     chế độ RNDIS. Khi PC bật lại, app thấy RNDIS đang bật nên không làm gì, nhưng PC không gửi được gói nào
     (kernel báo `rndis_host ... NETDEV WATCHDOG: transmit queue 0 timed out`, DHCP không có IP).
     Lỗi này xảy ra ở cả hai lần bật máy ngày 06/12/2026, phải rút cắm cáp bằng tay. Bây giờ: đang cắm PC,
     USB ở RNDIS mà **40 giây** không có dữ liệu thì `TetherClicker` **tắt, giữ 1,5 giây, rồi bật lại** tethering.
     Cách này tương đương rút cắm cáp: PC nhận lại thiết bị từ đầu. Nếu vẫn không có dữ liệu, các lần thử sau
     giãn dần (1, 2, 4, 8, tối đa 10 phút), và đếm lại từ đầu khi có dữ liệu. Thời gian 40 giây được đếm lại mỗi khi
     dashboard quay lại màn hình (bấm Home rồi mở lại thì không bị tắt/bật nhầm).
4. **Mạng USB lên**: PC nhận IP `192.168.42.71` qua DHCP của điện thoại. Script dispatcher đặt kết nối này
   `never-default` và bỏ DNS của điện thoại, nên internet của PC vẫn đi qua Wi-Fi.
5. **App tìm PC**: thử IP lần trước, rồi bảng ARP, rồi quét cả subnet `/24` của interface USB
   bằng `GET /api/stats` (kiểm tra response có `"cpu_cores"`). Sau đó mở **một** kết nối WebSocket `ws://PC:8082/ws`
   và giữ nguyên; service tự đẩy JSON xuống mỗi giây.
6. **PC tắt / rút cáp**: USB về lại `mtp,adb` và chia sẻ USB tắt. Sau 90 giây không có dữ liệu,
   app thôi giữ màn hình sáng và màn hình tự tắt theo thời gian chờ của máy.

Đo thực tế: mở app thì 5 giây sau chia sẻ USB đã bật. Thử mô phỏng PC tắt rồi bật (màn hình điện thoại tắt
và đang khoá, rút cáp 40 giây rồi cắm lại, không chạm vào máy): **6 giây** sau khi cắm, chia sẻ USB đã bật
và dashboard có số liệu.

Đo thực tế (đường truyền chết, giả lập bằng cách dừng service): 41 giây không có dữ liệu → bấm tắt → 1,5 giây sau bấm bật →
PC có IP sau khoảng 4 giây kể từ lúc tắt; dashboard tự quay lại. Trình tự trên PC
(`USB disconnect` → thiết bị thường → `USB disconnect` → RNDIS) giống hệt lúc rút cắm cáp bằng tay.
Chưa thử với một lần tắt/bật PC thật.

Đo thực tế (app 2.3, giả lập bằng `dumpsys battery set usb 0` rồi `dumpsys battery reset`, trong lúc app ở nền
và màn hình tắt): 1 giây sau khi có nguồn lại, `AutoStart` mở dashboard và sáng màn hình.

## Chuyện gì xảy ra khi tắt PC (app 2.5, 2.6)

- **Tắt máy bình thường** (app 2.6): systemd gửi SIGTERM cho `sysinfo` khoảng 0,7 giây sau `System is powering down`.
  Lúc này đường USB vẫn còn (log 17/12 00:28:57 → 00:28:58). Service xem hàng đợi job của systemd
  (`systemctl list-jobs`): có `poweroff.target`/`halt.target` thì gửi cho mọi app đang nối một gói đóng
  WebSocket mã **1001**, lý do **`poweroff`**. App nhận được thì **tắt màn hình và thoát ngay** (đã thử: 1,1 giây).
  Không báo khi PC **khởi động lại** (`reboot.target`) hay khi chỉ `systemctl --user restart/stop sysinfo`;
  journal ghi `nhan SIGTERM (...), khong bao app`. Thử mà không cần tắt máy: chạy service với
  `SYSINFO_TEST_SHUTDOWN=poweroff` rồi `kill -TERM`.
- **PC tắt đột ngột** (mất điện, treo, rút cáp) hoặc vào **Sleep**: không ai báo, nên dùng cách dưới.
- Dashboard đếm thời gian **không nhận được dữ liệu**, tính từ lần nhận gần nhất, hoặc từ lúc mở app / chạm vào màn hình.
  Những lần app tự mở *Settings* để bật lại tethering rồi quay về thì không tính là mở app.
- Đủ **10 phút** (`OFFLINE_EXIT_MS`): app tắt màn hình bằng `lockNow()` (nếu đã cấp quyền quản trị thiết bị) rồi thoát.
  Chưa cấp quyền thì app vẫn thoát, bỏ giữ màn hình sáng, và màn hình tắt theo thời gian chờ của máy.
- **[Deprecated]** Sau khi thoát, `OfflineWatch` mỗi phút hỏi `GET /api/stats` ở IP PC lần trước (và bảng ARP), chỉ khi cáp vẫn
  `connected` hoặc đã nhập IP thủ công. PC trả lời lại thì mở dashboard và sáng màn hình. Cách này bổ sung cho
  `AutoStart`, vì có trường hợp PC lên lại mà không có sự kiện USB hay nguồn sạc nào (ví dụ PC thức dậy từ Sleep).
- Tự thoát chỉ áp dụng khi app đang ở trên màn hình. Người dùng tự thoát app thì không có `OfflineWatch`;
  `AutoStart` vẫn mở app khi PC bật như trước.

## Cài đặt từ đầu

### PC (Ubuntu)

```bash
# 1. Service API, tự chạy khi bật PC (không cần sudo)
mkdir -p ~/.config/systemd/user
cat > ~/.config/systemd/user/sysinfo.service <<'EOF'
[Unit]
Description=sysinfo API cho app PC Monitor (cong 8082)

[Service]
ExecStart=/usr/bin/python3 /home/tungnd/Downloads/DashboardPC/sysinfo_server.py
Restart=on-failure
RestartSec=3

[Install]
WantedBy=default.target
EOF
systemctl --user daemon-reload
systemctl --user enable --now sysinfo
sudo loginctl enable-linger $USER      # để service chạy ngay khi boot, chưa cần đăng nhập

# 2. Không cho mạng USB của điện thoại chiếm đường internet
sudo install -m 755 -o root 90-usb-tether-no-default /etc/NetworkManager/dispatcher.d/
```

Cần có: `python3`, `nvidia-smi` (driver NVIDIA, nếu có GPU), `ip`, `udevadm`. Để build app thì cần thêm
`sudo apt install openjdk-17-jdk aapt dalvik-exchange apksigner zipalign android-sdk-platform-23`.

### Điện thoại (làm một lần)

1. Bật *Developer options → USB debugging*. Khi PC hỏi quyền, tick **"Always allow from this computer"**.
2. Cài app: `adb install -r PCMonitor-src/sysinfo-android/PCMonitor.apk`.
3. Bật Trợ năng: *Settings → Accessibility → "PC Monitor - tự bật chia sẻ USB"* → ON.
   Phải bật bằng tay trên máy, vì đây là quyền nhạy cảm và không bật qua adb.
4. Màn hình khoá nên để *None/Swipe*. Có PIN thì dashboard vẫn hiện trên màn hình khoá, nhưng
   Settings không mở được trên màn hình khoá có mật khẩu, nên bước tự bật chia sẻ USB có thể không chạy.
5. Để điện thoại luôn bật nguồn (PC sạc qua cáp). Nếu tắt hẳn vì hết pin thì máy không tự bật lại.
6. (App 2.5) Cho phép tự tắt màn hình: nhấn giữ dashboard → **"Cho phép tự tắt màn hình"** → **Kích hoạt**.
   Đây là quyền *quản trị thiết bị* chỉ gồm một chính sách: khoá (tắt) màn hình. Không có quyền này thì khi mất
   kết nối 10 phút, app vẫn thoát nhưng màn hình chỉ tắt theo thời gian chờ của máy.
   Muốn **gỡ app** thì phải tắt quyền trước: *Settings → Security → Device administrators → PC Monitor*.

## Service `sysinfo_server.py`

### Cấu hình

| Biến môi trường | Mặc định | Ý nghĩa |
|---|---|---|
| `SYSINFO_PORT` | `8082` | Cổng lắng nghe |
| `SYSINFO_BIND` | `0.0.0.0` | Địa chỉ bind |
| `SYSINFO_ALLOW` | *(trống = tất cả)* | Tiền tố IP được phép, ví dụ `192.168.42.,127.0.0.1` |
| `SYSINFO_LAT` / `SYSINFO_LON` | `10.82` / `106.63` | Toạ độ lấy thời tiết |
| `SYSINFO_PLACE` | `TP. Hồ Chí Minh` | Tên vị trí hiển thị |

Các hằng số trong code: `SAMPLE_SEC = 1` (CPU, mạng), `SLOW_SEC = 3` (GPU, IP; ban đầu 2, chủ dự án
tăng lên 5, rồi đặt lại 3 ngày 05/12/2026), `WEATHER_SEC = 900`, `WEATHER_RETRY_SEC = 60`.

Muốn đặt biến môi trường cho service: thêm `Environment=SYSINFO_PLACE=...` vào mục `[Service]` của unit,
sau đó chạy `systemctl --user daemon-reload && systemctl --user restart sysinfo`.

### API

- `GET /`: `{"service": "sysinfo", "api": "/api/stats", "ws": "/ws"}`. `GET /ws` không kèm `Upgrade` thì trả 404.
- `WS /ws` (**app dùng cái này**): WebSocket (RFC 6455) trên cùng cổng 8082. Sau khi bắt tay, service đẩy một
  frame text chứa JSON (giống hệt `/api/stats`) ngay khi luồng đo có mẫu mới, tức mỗi giây. Nếu 3 giây chưa có mẫu
  mới thì gửi lại mẫu cũ để giữ kết nối. Service trả lời ping bằng pong và đáp lại frame close. Kết nối bị huỷ
  nếu dữ liệu không được ACK trong 10 giây (`TCP_USER_TIMEOUT`), ví dụ khi rút cáp.
  Thử bằng tay: `websocat ws://127.0.0.1:8082/ws` (nếu có cài).
- `POST /api/weather/refresh` (app 2.4, nút làm mới trên thẻ thời tiết): đánh thức luồng thời tiết để gọi Open-Meteo
  ngay, chờ tối đa 15 giây, rồi trả `{"ok": true, "updated": "12:50", "error": ""}`. Khi lỗi, `error` là câu tiếng Việt
  ngắn (ví dụ "quá giờ khi kết nối Open-Meteo (mạng của PC chậm hoặc chặn HTTPS)") và app hiện nó lên.
  Nếu lần lấy gần nhất mới cách chưa tới 10 giây (`WEATHER_MIN_GAP`), service trả luôn kết quả đó, không gọi lại API.
  **Chu kỳ tự động 15 phút vẫn giữ**, tính lại từ lần lấy gần nhất (kể cả lần bấm tay).
  Thử bằng tay: `curl -X POST http://127.0.0.1:8082/api/weather/refresh`
- Khi PC tắt máy, service gửi frame đóng WebSocket (opcode 8) mã `1001` + chữ `poweroff` trước khi thoát
  (app 2.6 tắt màn hình ngay). App cũ chỉ thấy mất kết nối.
- `GET /api/stats`: khoảng 1,3 KB JSON, lấy từ bản chụp mà luồng nền đã đo sẵn nên trả lời ngay. App dùng nó để
  dò tìm PC, và làm đường dự phòng nếu service không có `/ws`:

```json
{
  "cores": 16,
  "cpu_name": "Intel Core i5-13400F",
  "ram_name": "Kingston DDR4-3200 2×16GB",
  "time": "01:28:35", "date": "05/12/2026",
  "uptime": 13292.73, "load": [0.05, 0.23, 0.17],
  "cpu": 0.8, "cpu_cores": [2.0, 0.0, 1.0, 0.0, "..."], "cpu_freq": 1496, "cpu_temp": 32.0,
  "mem": {"total": 33475338240, "used": 5515841536, "swap_total": 8589930496, "swap_used": 0},
  "net": [{"iface": "wlp3s0", "ip": "192.168.1.x", "rx": 4219.2, "tx": 2174.0}],
  "net_total": {"rx": 1723.3, "tx": 1300.4, "ifaces": ["wlp3s0", "enx06712e3dc2f7", "enp4s0"],
                "main": "wlp3s0", "ip": "192.168.1.x"},
  "gpus": [{"name": "NVIDIA GeForce RTX 3060", "util": 8.0, "mem_used": 472907776.0,
            "mem_total": 12884901888.0, "temp": 44.0, "power": 9.66, "fan": 0.0}],
  "weather": {"place": "TP. Hồ Chí Minh", "temp": 26.6, "feels": 31.9, "humidity": 84, "wind": 3.7,
              "code": 0, "desc": "Trời quang", "icon": "🌙", "updated": "01:26",
              "days": [{"label": "Hôm nay", "icon": "☔", "desc": "Mưa rào nhẹ",
                        "min": 25.1, "max": 35.1, "rain": 39}, "..."]}
}
```

Nguồn dữ liệu:
- **CPU, RAM, mạng, nhiệt độ:** `/proc`, `/sys`.
- **GPU:** gọi `nvidia-smi` mỗi 3 giây (`SLOW_SEC`).
- **IP:** gọi `ip -4 -o addr`.
- **Tổng mạng (`net_total`):** cộng tốc độ (byte/s) của các card mạng thật, tức các interface có `/sys/class/net/X/device`:
  Wi-Fi, LAN, cáp USB tới điện thoại. Không cộng interface ảo như `tailscale0`, vì lưu lượng của nó đã đi qua
  Wi-Fi, cộng vào sẽ bị đếm hai lần. `docker*`, `veth*`, `lo`... đã bị loại từ trước. `main` là interface
  của default route (đọc `/proc/net/route`). `net` (từng interface) vẫn được trả để tương thích.
- **Tên CPU:** `/proc/cpuinfo`, rút gọn (bỏ `(R)`, `(TM)`, `13th Gen`, `@ x GHz`, `Processor`).
- **Tên RAM:** `udevadm info -p /sys/devices/virtual/dmi/id` (SMBIOS, không cần root). Chỉ đọc một lần lúc khởi động.
- **Thời tiết:** Open-Meteo `/v1/forecast` (`current` + `daily` 3 ngày, `timezone=auto`). Mã WMO được đổi sang
  mô tả tiếng Việt và emoji Unicode 6 (☀ ⛅ ☁ 🌁 ☂ ☔ ❄ ⚡ 🌙) để Android 5 hiển thị được.
  Khi lỗi mạng, service giữ số liệu cũ.
- Không còn trả `hostname`, `os`, `kernel`, `disks` (đã bỏ theo yêu cầu).

### Chi phí tài nguyên (đo thực tế, điện thoại đang nhận dữ liệu mỗi giây)

So sánh ngày 05/12/2026, mỗi lần đo 120 giây (`/proc/PID/stat`), `SLOW_SEC=5`:

| | HTTP mỗi giây (trước) | WebSocket (bây giờ) |
|---|---|---|
| CPU của tiến trình Python (chưa tính `nvidia-smi`) | 0,167% một core (20 tick) | 0,108% một core (13 tick) |
| RAM | khoảng 25 MB, 4 luồng | khoảng 25 MB, 5 luồng (thêm 1 luồng giữ kết nối WebSocket) |
| Kết nối TCP | mở mới mỗi giây, khoảng 60 kết nối TIME-WAIT | 1 kết nối giữ nguyên, 0 TIME-WAIT |
| Mỗi giây trên dây | bắt tay TCP + header HTTP hai chiều + JSON | chỉ 1 frame (2–4 byte header) + JSON khoảng 1,3 KB |

Tính cả cgroup của service (Python + các lần gọi `nvidia-smi`), đo 120 giây lúc 18:35 ngày 05/12/2026 khi đang
dùng WebSocket và `SLOW_SEC=5`:

| | Giá trị |
|---|---|
| CPU tổng | 0,73% một core (0,046% toàn CPU 16 luồng): Python 0,11%, `nvidia-smi` 0,63% (khoảng 85%) |
| RAM | RSS khoảng 25 MB (cgroup 14 MB), 4–5 luồng, 4–5 fd |
| USB | PC gửi 1,6 KB/s (WebSocket chiếm 1,33 KB/s), nhận 0,13 KB/s |
| GPU | P8, khoảng 9 W, truy vấn không đánh thức GPU |
| App trên điện thoại | khoảng 3% CPU (một lần `top`), RSS khoảng 92 MB |

Sau khi đặt **`SLOW_SEC=3`** (đang dùng), đo lại 120 giây: CPU tổng **1,21% một core** (0,075% toàn CPU):
Python 0,12%, `nvidia-smi` 1,08%. RAM không đổi, GPU vẫn ở P8.

Muốn giảm thêm thì phải giảm `nvidia-smi` (tăng `SLOW_SEC` hoặc dùng NVML, đã thử ở bước 1 rồi revert).
Kết nối WebSocket chỉ đóng/mở lại khi app rời màn hình (bấm Home, mở Settings để bật tethering) hoặc khi
tethering bị ngắt. Ngoài các lúc đó, một kết nối đã giữ liên tục hơn 1 giờ 40 phút. Số đo cũ hơn (0,8–1,8% một core, khi `nvidia-smi` còn chạy mỗi giây) nằm ở bước 1 của lịch sử.

Đã thử một bản tối ưu: đọc GPU qua NVML (ctypes), ngừng đo khi không có request, `SLOW_SEC=5`. Bản này giảm CPU
còn 0,33% khi app đang gọi và 0% khi rảnh, nhưng RAM tăng lên khoảng 40 MB. Bản đó đã được **revert theo yêu cầu**,
chỉ giữ ý tưởng `SLOW_SEC=5`.

## App "PC Monitor" (bản 2.6, `vn.sysinfo.monitor`)

### Giao diện

- Toàn màn hình (immersive): ẩn thanh trạng thái và thanh điều hướng; vuốt từ cạnh vào để hiện tạm.
- **Hàng trên:** CPU · RAM · GPU. Tiêu đề chữ lớn, đậm, cùng màu biểu đồ (xanh dương, tím, xanh lá); tên
  linh kiện nhỏ màu xám phía sau; biểu đồ 90 giây.
- **Hàng dưới:** **Mạng** (trái) | **Thời tiết** (phải). Không còn header và thẻ ổ đĩa.
- **Thẻ mạng** (bố cục giống thẻ GPU, gộp mọi card mạng thành 1): tiêu đề **MẠNG** màu cam, phía sau là
  interface ra internet và IP; số lớn là tốc độ nhận ↓ (cam), bên cạnh là tốc độ gửi ↑ (xanh ngọc); dòng
  "Đỉnh 90 giây"; biểu đồ 90 giây có 2 đường (nhận có tô nền, gửi chỉ có nét). Thang đo tự co giãn theo
  đỉnh (10K, 20K, 50K … KB/s, thấp nhất 10 KB/s) và được ghi ở góc trên biểu đồ.
- **Thẻ thời tiết:** góc trên bên phải là ô ngày giờ của PC (giờ to màu xanh ở trên, ngày/tháng/năm ở dưới),
  ngăn với thời tiết bằng một đường kẻ dọc và một đường kẻ ngang. Bên trái ô là biểu tượng, nhiệt độ, mô tả,
  cảm giác như (vàng từ 35°, đỏ từ 40°). Phía dưới trải hết chiều ngang: độ ẩm, gió, dự báo 3 ngày
  (`Hôm nay`, `Ngày mai`, thứ), gồm cao/thấp và % mưa.
- **Nút làm mới thời tiết** (2.4): ở bên phải dòng "Độ ẩm · Gió", gồm chữ "cập nhật HH:MM" và biểu tượng ↻
  (tự vẽ bằng Canvas, vì font Android 5 có thể không có ký tự này). Bấm vào thì nút đổi thành "đang cập nhật…" và
  biểu tượng quay tròn. Lấy xong thì giờ cập nhật đổi theo; lỗi thì hiện thông báo kèm lý do. Khi chưa có dữ liệu
  thời tiết, nút hiện chữ "thử lại". Vùng bấm rộng hơn biểu tượng, và nhấn giữ trên nút không mở hộp thoại cài đặt.
- Màn hình ngang chứa vừa mọi thứ, không phải cuộn. Xoay dọc thì các thẻ xếp chồng.
- **Nhấn giữ màn hình** để mở cài đặt kết nối: để trống là *Tự động* (cổng 8082); nhập `IP:cổng` để chọn thủ công;
  nhập `:cổng` để tự dò với cổng khác.

### Thành phần mã nguồn

| File | Vai trò |
|---|---|
| `MainActivity.java` | Dashboard, giữ màn hình sáng khi đang cắm PC hoặc vừa có dữ liệu (90 giây), nhờ bật tethering khi cần (thử lại mỗi 30 giây, lần cắm mới thì thử ngay), immersive |
| `DashboardView.java` | Vẽ toàn bộ bằng Canvas |
| `Poller.java` | Tìm PC (`GET /api/stats`), rồi giữ kết nối WebSocket `/ws` để nhận dữ liệu mỗi giây. Tự viết client WebSocket (Android 5 không có sẵn): bắt tay, kiểm tra `Sec-WebSocket-Accept`, đọc frame, trả lời ping. Im lặng 5 giây thì coi là mất kết nối và nối lại; 3 lần lỗi liên tiếp thì dò lại PC. Service không có `/ws` thì quay về gọi HTTP mỗi giây và cứ 60 giây thử lại WebSocket |
| `AutoStart.java` | Bộ thu `BOOT_COMPLETED`, `USB_STATE`, `ACTION_POWER_CONNECTED`: mở app, đánh thức màn hình |
| `AdminReceiver.java` | (2.5) Quyền quản trị thiết bị chỉ để `lockNow()` (tắt màn hình), chính sách duy nhất `force-lock` (`res/xml/device_admin.xml`) |
| `OfflineWatch.java` | **[Deprecated]** (2.5) Sau khi app tự thoát vì mất kết nối: mỗi phút hỏi service trên PC (IP lần trước, bảng ARP; tối đa 4 địa chỉ, chỉ khi đang cắm PC). PC trả lời lại thì mở dashboard |
| `TetherClicker.java` | Dịch vụ Trợ năng bấm "USB tethering". Chỉ hoạt động khi app yêu cầu, tối đa 15 giây, chỉ trong `com.android.settings` |
| `UsbTether.java` | Đọc trạng thái USB (`connected`, `configured`, `rndis`) |

### Build và cập nhật app

```bash
cd PCMonitor-src/sysinfo-android
./build.sh                      # -> PCMonitor.apk (ký bằng debug.keystore, phải giữ file này để cài đè)
```

Khi chia sẻ USB đang bật, **adb qua USB không dùng được** (máy Kyocera này chỉ để lại RNDIS). Vì vậy app được cập nhật
bằng **adb qua mạng** trên chính đường USB tethering (`192.168.42.129:5555`), không cần tắt tethering:

```bash
./deploy.sh            # adb connect 192.168.42.129:5555 -> install -r PCMonitor.apk -> mở lại app (~2 giây)
./deploy.sh --build    # build rồi cài
```

Đã kiểm chứng: cài đè qua mạng mất 2,3 giây; tethering vẫn bật (`rndis,adb`), dashboard vẫn gọi API khoảng 1 lần/giây,
dịch vụ Trợ năng vẫn được giữ.

**Bật adb qua mạng (chỉ làm lại sau mỗi lần ĐIỆN THOẠI khởi động lại).** Bật/tắt PC thì không ảnh hưởng.
Máy không lưu được `persist.adb.tcp.port`, nên sau khi điện thoại khởi động lại cổng 5555 sẽ đóng:
1. Chạy sẵn: `adb wait-for-device && adb tcpip 5555`
2. Trên điện thoại: *Settings → More → Tethering* → tắt "USB tethering". adb qua USB xuất hiện lại và lệnh trên chạy.
3. Mở lại app (`adb shell am start -n vn.sysinfo.monitor/.MainActivity` hoặc bấm icon), app tự bật lại tethering.

Bảo mật: điện thoại đang tắt Wi-Fi, nên cổng 5555 chỉ truy cập được qua cáp USB (`usb0`). Máy lạ kết nối vào vẫn phải
được chấp nhận khoá RSA trên điện thoại. Nếu bật Wi-Fi điện thoại thì cổng này cũng lộ ra mạng Wi-Fi. Khi đó nên
khởi động lại điện thoại để đóng nó, hoặc chạy `adb -s 192.168.42.129:5555 usb`.

Nếu thay đổi service có ảnh hưởng tới cách app tìm PC (ví dụ trường `cpu_cores`), **cài app trước rồi mới restart service**.

## Vận hành

```bash
systemctl --user status sysinfo          # trạng thái service
systemctl --user restart sysinfo         # chạy lại sau khi sửa sysinfo_server.py
journalctl --user -u sysinfo -f          # log (lỗi thời tiết ghi "weather: loi ...")
systemctl --user disable --now sysinfo   # tắt hẳn
curl -s http://127.0.0.1:8082/api/stats | python3 -m json.tool
adb -s 192.168.42.129:5555 logcat -s PCMonitor   # log app (qua adb mạng), gồm "-> thoat app" và "OfflineWatch"
```

## Hạn chế và lưu ý

- **Vì sao phải dùng Trợ năng:** trên KYV37 (Android 5.1.1), app thường, `adb shell` và `svc usb` đều thiếu
  quyền `MANAGE_USB`, nên không bật được tethering hay đổi chế độ USB. Chỉ ứng dụng Settings của hệ thống làm được.
  Các cách đã thử và thất bại: `ConnectivityManager.setUsbTethering` (SecurityException), đặt chế độ USB mặc định
  sang RNDIS qua `app_process` hoặc `svc usb setFunction`, bật Trợ năng qua `settings put` (bị chặn có chủ đích).
- **Nhãn công tắc phụ thuộc ngôn ngữ máy.** Máy đang để tiếng Anh, nhãn là "USB tethering". Nếu đổi ngôn ngữ,
  thêm nhãn mới vào `LABELS` trong `TetherClicker.java`.
- App sẽ tự bật chia sẻ USB khi cắm vào **bất kỳ** máy tính nào.
- Nếu dừng service lâu (bảo trì), app sẽ coi đường truyền là chết và tắt/bật tethering theo chu kỳ giãn dần
  (1, 2, 4, 8, 10 phút). Mỗi lần như vậy, kết nối adb qua mạng bị ngắt khoảng 4 giây.
- Nếu force-stop app thì các bộ thu tự động ngừng chạy cho đến khi mở app lại.
- **Internet của PC (Wi-Fi) hay chập chờn.** Log ghi nhận NetworkManager rơi về `CONNECTED_SITE` lúc
  00:52–00:55, 01:05–01:06, 01:21–01:22 ngày 05/12/2026. Nguyên nhân không phải do cáp USB. Trong lúc đó,
  lấy thời tiết bị lỗi DNS và tự thử lại.
- `sysinfo.service` trỏ thẳng tới `~/Downloads/DashboardPC/sysinfo_server.py`. Chuyển thư mục thì phải sửa `ExecStart`.
- **Một số mạng chặn HTTPS tới Open-Meteo.** Ngày 13/12/2026, ở mạng Wi-Fi `172.16.x`: DNS và TCP cổng 443
  vẫn kết nối được, HTTP cổng 80 trả 200, nhưng bắt tay TLS bị treo (`_ssl.c: The handshake operation timed out`).
  Vì vậy không có dữ liệu thời tiết. Code không sai; muốn chạy được ở mạng đó thì phải lấy qua HTTP (chưa làm).
- Mạng USB: PC `192.168.42.71` (ổn định qua các lần bật lại), điện thoại `192.168.42.129`.

## Lịch sử thay đổi (tóm tắt phiên làm việc 04–05/12/2026)

| Bước | Thay đổi |
|---|---|
| 1 | Đo tài nguyên service: rất nhẹ (khoảng 1% một core, 21 MB). Thử tối ưu bằng NVML, ngừng đo khi rảnh, `SLOW_SEC=5`, rồi **revert** theo yêu cầu |
| 2 | App 1.2: tự mở khi khởi động hoặc cắm cáp, đánh thức màn hình, hiện trên màn hình khoá, cổng mặc định 8082 (trước đây nút "Tự động" ép cổng về 8080) |
| 3 | Thử bật tethering bằng API ẩn và đặt chế độ USB mặc định, đều thất bại vì `MANAGE_USB`. Chuyển sang dịch vụ Trợ năng `TetherClicker` |
| 4 | Sửa lỗi rút rồi cắm lại cáp khi dashboard đang mở không tự bật tethering (ngưỡng rút cáp hạ từ 5 xuống 3 giây) |
| 5 | App 1.3: toàn màn hình, ẩn thanh điều hướng; bỏ kernel khỏi header |
| 6 | Service tự chạy khi bật PC bằng `systemd --user` (thay cho chạy tay) |
| 7 | Service thêm thời tiết Open-Meteo (TP.HCM). App 1.4: Mạng sang trái, bỏ thẻ ổ đĩa, thêm thẻ thời tiết |
| 8 | Service bỏ `hostname` và `os`. App 1.5: bỏ header, giờ và ngày chuyển vào thẻ thời tiết; tìm PC bằng `"cpu_cores"` |
| 9 | Service bỏ `kernel` và `cpu_model`. App 1.6–1.7: tiêu đề CPU/RAM/GPU lớn, đậm, có màu; ô ngày giờ ở góc phải có đường kẻ phân cách; dự báo trải hết chiều ngang |
| 10 | Service bỏ `disks`, thêm `cpu_name` và `ram_name`. App 1.8: hiện tên CPU/RAM giống GPU |
| 11 | App 1.9: điện thoại cắm cố định vào PC, bật PC phải tự bật tethering. Thêm thử lại mỗi 30 giây khi tethering bị tắt (PC reset cổng USB lúc boot), lần cắm mới thì bỏ giới hạn. Đã kiểm chứng với màn hình tắt và đang khoá: 6 giây |
| 12 | adb qua mạng (`adb tcpip 5555`, dùng qua đường USB tethering) và `deploy.sh`: cập nhật app mà không cần tắt tethering |
| 13 | Đổi từ gọi REST mỗi giây sang **WebSocket** `/ws` trên cổng 8082 (service đẩy JSON mỗi giây qua 1 kết nối). Giữ `GET /api/stats` để dò PC, `curl` và dự phòng. App 2.0: client WebSocket tự viết, tự quay về HTTP nếu service không có `/ws`. Đã kiểm chứng: nối lại 1 giây sau khi restart service; với service bản cũ thì dùng HTTP; service mới lên lại thì quay về WebSocket trong 60 giây |
| 14 | `SLOW_SEC` 5 → 3 giây (GPU, IP cập nhật nhanh hơn). CPU tổng tăng từ 0,73% lên 1,21% một core, chủ yếu do `nvidia-smi` |
| 15 | Nhánh `net-chart`: service thêm `net_total` (tổng các card mạng thật, bỏ `tailscale0`), app 2.1 vẽ thẻ mạng giống thẻ GPU với 1 biểu đồ gộp nhận/gửi thay cho danh sách từng interface |
| 16 | App 2.2: PC tắt mà cổng USB vẫn cấp điện thì lúc bật lại tethering "bật" nhưng chết (log 10:29 và 10:50 ngày 06/12). Thêm giám sát: 40 giây không có dữ liệu thì `TetherClicker` tắt rồi bật lại tethering (giãn dần tới 10 phút). `AutoStart.sync()` để lần đổi chế độ USB đó không bị tưởng là cắm mới |
| 17 | App 2.3: tắt PC sau khi đã thoát app thì lúc bật lại app không tự mở, vì điện thoại không thấy rút USB, chỉ thấy mất/có nguồn sạc. `AutoStart` nghe thêm `ACTION_POWER_CONNECTED` (khi USB `connected`) và ghi log quyết định (`adb logcat -s PCMonitor`) |
| 18 | Nút làm mới thời tiết: service thêm `POST /api/weather/refresh` (luồng thời tiết chờ `Condition` thay cho `sleep`, chống bấm liên tục 10 giây, lỗi trả câu tiếng Việt). App 2.4 vẽ nút ↻ ở dòng "Độ ẩm · Gió", quay tròn khi đang lấy. Đã thử cả đường lỗi (mạng `172.16.x` ngày 13/12 chặn HTTPS tới Open-Meteo) lẫn đường thành công (bản tạm gọi qua HTTP): 1,6 giây |
| 19 | App 2.5: PC tắt mà cổng USB vẫn cấp điện thì app vẫn thấy "đang cắm PC" nên giữ màn hình sáng mãi. Nay 10 phút không có dữ liệu thì tự thoát và tắt màn hình (`DevicePolicyManager.lockNow`, cần cấp quyền quản trị thiết bị một lần). `OfflineWatch` mỗi phút hỏi lại PC để mở dashboard khi PC lên mà không có sự kiện USB/nguồn (ví dụ PC thức dậy từ Sleep) |
| 20 | App 2.6 + service: tắt PC thì service báo ngay cho app (gói đóng WebSocket mã 1001, lý do `poweroff`). App tắt màn hình và thoát trong khoảng 1 giây, không chờ 10 phút. Service phân biệt tắt máy với khởi động lại và restart service qua `systemctl list-jobs`. Đã thử trên điện thoại: restart service thì app ở lại; giả lập tắt máy (`SYSINFO_TEST_SHUTDOWN=poweroff`) thì màn hình tắt sau 1,1 giây, và `OfflineWatch` mở lại app khoảng 1 phút sau khi service chạy lại |

## Chưa kiểm chứng

- Chưa thử **khởi động lại PC thật** từ đầu đến cuối. Đã kiểm chứng: service chạy bằng systemd; rút cáp 40 giây
  rồi cắm lại khi màn hình điện thoại tắt và đang khoá (tự bật sau 6 giây). Sau lần bật PC thật, kiểm tra bằng
  `journalctl -b -u NetworkManager | grep "enx.*new lease"` (thời điểm PC nhận IP từ điện thoại).
- Chưa xác nhận tên RAM `Kingston DDR4-3200 2×16GB` có bị cắt chữ ở chế độ ngang (thẻ chỉ rộng 1/3 màn hình) hay không.
