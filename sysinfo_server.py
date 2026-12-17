#!/usr/bin/env python3
"""
sysinfo_server.py - API thong tin he thong Ubuntu cho app Android "PC Monitor".
Ket noi qua cap USB (USB tethering). Chi dung thu vien chuan Python 3.

  WS  /ws         -> WebSocket: service tu day JSON (giong /api/stats) moi giay
                     qua 1 ket noi giu nguyen (app dung cach nay)
  GET /api/stats  -> JSON thong tin he thong (app dung de do tim PC; curl; du phong)
  POST /api/weather/refresh
                  -> lay thoi tiet ngay (nut lam moi tren app), cho toi da 15 giay,
                     tra {"ok", "updated", "error"}; chu ky tu dong 15 phut van giu
  GET /           -> JSON ngan de kiem tra service con song

Tat PC: systemd gui SIGTERM cho service. Neu he thong dang TAT MAY (khong phai khoi dong lai, khong phai
"systemctl --user restart/stop sysinfo") thi service gui frame dong WebSocket ma 1001, ly do "poweroff",
cho moi app dang noi -> app tat man hinh ngay, khong cho 10 phut. Duong USB van con luc nay (service
bi dung ~0,7 giay sau "System is powering down", truoc khi mang bi ngat).

Bien moi truong:
  SYSINFO_PORT   cong lang nghe (mac dinh 8082)
  SYSINFO_BIND   dia chi bind (mac dinh 0.0.0.0)
  SYSINFO_ALLOW  tien to IP duoc phep, cach nhau dau phay
                 vd "192.168.42.,127.0.0.1"  (de trong = cho phep tat ca)
  SYSINFO_LAT / SYSINFO_LON / SYSINFO_PLACE
                 vi tri lay thoi tiet tu Open-Meteo (mac dinh TP. Ho Chi Minh)
  SYSINFO_TEST_SHUTDOWN
                 chi de thu: "poweroff" = coi moi lan nhan SIGTERM la tat may
"""
import base64
import hashlib
import json
import os
import re
import select
import signal
import socket
import struct
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import date
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("SYSINFO_PORT", "8082"))
BIND = os.environ.get("SYSINFO_BIND", "0.0.0.0")
ALLOW = [p.strip() for p in os.environ.get("SYSINFO_ALLOW", "").split(",") if p.strip()]

SAMPLE_SEC = 1.0        # chu ky do CPU / mang
SLOW_SEC = 3.0          # chu ky GPU / IP (ton thoi gian hon)
WEATHER_SEC = 900       # chu ky lay thoi tiet (Open-Meteo cap nhat 15 phut/lan)
WEATHER_RETRY_SEC = 60  # loi mang (vd luc moi khoi dong) -> thu lai som
WEATHER_MIN_GAP = 10    # bam lam moi lien tuc: trong 10 giay sau lan lay gan nhat thi khong goi lai API
WEATHER_LAT = float(os.environ.get("SYSINFO_LAT", "10.82"))
WEATHER_LON = float(os.environ.get("SYSINFO_LON", "106.63"))
WEATHER_PLACE = os.environ.get("SYSINFO_PLACE", "TP. Hồ Chí Minh")


def read(path, default=""):
    try:
        with open(path) as f:
            return f.read()
    except OSError:
        return default


# ====================================================================== CPU
def cpu_times():
    """{ 'cpu': (total, idle), 'cpu0': ..., ... } tu /proc/stat."""
    out = {}
    for line in read("/proc/stat").splitlines():
        if not line.startswith("cpu"):
            break
        p = line.split()
        v = [int(x) for x in p[1:]]
        idle = v[3] + (v[4] if len(v) > 4 else 0)          # idle + iowait
        out[p[0]] = (sum(v[:8]), idle)                       # bo guest (da tinh trong user)
    return out


def cpu_usage(prev, now):
    res = {}
    for k, (tot, idle) in now.items():
        if k in prev:
            dt, di = tot - prev[k][0], idle - prev[k][1]
            res[k] = round(100.0 * (dt - di) / dt, 1) if dt > 0 else 0.0
    return res


def cpu_freq_mhz():
    # Uu tien sysfs (chinh xac hon /proc/cpuinfo tren CPU hybrid nhu i5-13400F)
    base = "/sys/devices/system/cpu"
    vals = []
    try:
        for d in os.listdir(base):
            if d.startswith("cpu") and d[3:].isdigit():
                v = read(f"{base}/{d}/cpufreq/scaling_cur_freq").strip()
                if v.isdigit():
                    vals.append(int(v) / 1000)
    except OSError:
        pass
    if not vals:
        for line in read("/proc/cpuinfo").splitlines():
            if line.startswith("cpu MHz"):
                try:
                    vals.append(float(line.split(":", 1)[1]))
                except ValueError:
                    pass
    return round(sum(vals) / len(vals)) if vals else None


def cpu_temp():
    """Nhiet do CPU (Package/Tctl), fallback sang thermal_zone."""
    base = "/sys/class/hwmon"
    try:
        for hw in sorted(os.listdir(base)):
            d = f"{base}/{hw}"
            if read(f"{d}/name").strip() not in ("coretemp", "k10temp", "zenpower"):
                continue
            first = None
            for f in sorted(os.listdir(d)):
                if not f.endswith("_input"):
                    continue
                v = read(f"{d}/{f}").strip()
                if not v.lstrip("-").isdigit():
                    continue
                label = read(f"{d}/{f[:-6]}_label").strip()
                if label.startswith(("Package", "Tctl", "Tdie")):
                    return round(int(v) / 1000, 1)
                if first is None:
                    first = round(int(v) / 1000, 1)
            if first is not None:
                return first
    except OSError:
        pass
    temps = []
    try:
        for z in os.listdir("/sys/class/thermal"):
            if z.startswith("thermal_zone"):
                v = read(f"/sys/class/thermal/{z}/temp").strip()
                if v.isdigit() and int(v) > 0:
                    temps.append(int(v) / 1000)
    except OSError:
        pass
    return round(max(temps), 1) if temps else None


# ====================================================================== RAM
def memory():
    m = {}
    for line in read("/proc/meminfo").splitlines():
        k, _, v = line.partition(":")
        p = v.split()
        if p and p[0].isdigit():
            m[k] = int(p[0]) * 1024
    total = m.get("MemTotal", 0)
    avail = m.get("MemAvailable", m.get("MemFree", 0))
    st, sf = m.get("SwapTotal", 0), m.get("SwapFree", 0)
    return {"total": total, "used": total - avail, "swap_total": st, "swap_used": st - sf}


# ====================================================================== Mang
SKIP_IFACE = ("lo", "docker", "veth", "br-", "virbr", "ifb", "tun", "tap")


def net_bytes():
    out = {}
    for line in read("/proc/net/dev").splitlines()[2:]:
        name, _, rest = line.partition(":")
        name = name.strip()
        f = rest.split()
        if name.startswith(SKIP_IFACE) or len(f) < 9:
            continue
        out[name] = (int(f[0]), int(f[8]))
    return out


def ipv4_addrs():
    res = {}
    try:
        txt = subprocess.run(["ip", "-4", "-o", "addr"], capture_output=True,
                             text=True, timeout=2).stdout
        for line in txt.splitlines():
            p = line.split()
            if len(p) >= 4 and p[1] != "lo":
                res[p[1]] = p[3].split("/")[0]
    except (OSError, subprocess.SubprocessError):
        pass
    return res


def physical_ifaces():
    """Card mang that (co /sys/class/net/X/device): Wi-Fi, LAN, cap USB.
    Bo interface ao (tailscale0...) vi luu luong cua no da tinh trong card that -> tranh dem 2 lan."""
    try:
        return {n for n in os.listdir("/sys/class/net")
                if os.path.exists(f"/sys/class/net/{n}/device")}
    except OSError:
        return set()


def default_iface():
    """Interface cua default route co metric nho nhat (doc /proc/net/route, khong goi lenh)."""
    best = None
    for line in read("/proc/net/route").splitlines()[1:]:
        f = line.split()
        if len(f) >= 8 and f[1] == "00000000" and f[7] == "00000000" and int(f[3], 16) & 1:
            if best is None or int(f[6]) < best[0]:
                best = (int(f[6]), f[0])
    return best[1] if best else ""


# ====================================================================== GPU NVIDIA
def gpu_info():
    try:
        r = subprocess.run(
            ["nvidia-smi",
             "--query-gpu=name,utilization.gpu,memory.used,memory.total,"
             "temperature.gpu,power.draw,fan.speed",
             "--format=csv,noheader,nounits"],
            capture_output=True, text=True, timeout=3)
    except (OSError, subprocess.SubprocessError):
        return []

    def num(x):
        try:
            return float(x)
        except ValueError:          # "[N/A]"
            return None

    gpus = []
    for line in r.stdout.strip().splitlines():
        f = [x.strip() for x in line.split(",")]
        if len(f) >= 7:
            gpus.append({"name": f[0], "util": num(f[1]),
                         "mem_used": (num(f[2]) or 0) * 1048576,
                         "mem_total": (num(f[3]) or 0) * 1048576,
                         "temp": num(f[4]), "power": num(f[5]), "fan": num(f[6])})
    return gpus


# ====================================================================== Thoi tiet (Open-Meteo)
# Ma thoi tiet WMO -> (mo ta, bieu tuong). Chi dung emoji co tu Unicode 6 (Android 5 hien duoc).
WMO = {
    0: ("Trời quang", "☀"), 1: ("Ít mây", "⛅"), 2: ("Mây rải rác", "⛅"), 3: ("Nhiều mây", "☁"),
    45: ("Sương mù", "🌁"), 48: ("Sương mù", "🌁"),
    51: ("Mưa phùn nhẹ", "☂"), 53: ("Mưa phùn", "☂"), 55: ("Mưa phùn dày", "☂"),
    56: ("Mưa phùn lạnh", "☂"), 57: ("Mưa phùn lạnh", "☂"),
    61: ("Mưa nhỏ", "☔"), 63: ("Mưa vừa", "☔"), 65: ("Mưa to", "☔"),
    66: ("Mưa lạnh", "☔"), 67: ("Mưa lạnh", "☔"),
    71: ("Tuyết nhẹ", "❄"), 73: ("Tuyết", "❄"), 75: ("Tuyết dày", "❄"), 77: ("Tuyết hạt", "❄"),
    80: ("Mưa rào nhẹ", "☔"), 81: ("Mưa rào", "☔"), 82: ("Mưa rào rất to", "☔"),
    85: ("Mưa tuyết", "❄"), 86: ("Mưa tuyết", "❄"),
    95: ("Dông", "⚡"), 96: ("Dông, mưa đá", "⚡"), 99: ("Dông, mưa đá", "⚡"),
}
THU = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]


def wmo(code, is_day=1):
    desc, icon = WMO.get(code, ("Không rõ", "?"))
    if code in (0, 1) and not is_day:
        icon = "🌙"
    return desc, icon


def fetch_weather():
    q = urllib.parse.urlencode({
        "latitude": WEATHER_LAT, "longitude": WEATHER_LON,
        "current": "temperature_2m,relative_humidity_2m,apparent_temperature,"
                   "weather_code,wind_speed_10m,is_day",
        "daily": "weather_code,temperature_2m_max,temperature_2m_min,"
                 "precipitation_probability_max",
        "timezone": "auto", "forecast_days": 3})
    with urllib.request.urlopen("https://api.open-meteo.com/v1/forecast?" + q, timeout=10) as r:
        j = json.load(r)
    cur, dl = j["current"], j["daily"]
    desc, icon = wmo(cur["weather_code"], cur.get("is_day", 1))
    days = []
    for i, ds in enumerate(dl["time"]):
        label = ("Hôm nay", "Ngày mai")[i] if i < 2 else THU[date.fromisoformat(ds).weekday()]
        d_desc, d_icon = wmo(dl["weather_code"][i])
        days.append({"label": label, "icon": d_icon, "desc": d_desc,
                     "min": dl["temperature_2m_min"][i], "max": dl["temperature_2m_max"][i],
                     "rain": dl["precipitation_probability_max"][i]})
    return {"place": WEATHER_PLACE, "temp": cur["temperature_2m"],
            "feels": cur["apparent_temperature"], "humidity": cur["relative_humidity_2m"],
            "wind": cur["wind_speed_10m"], "code": cur["weather_code"],
            "desc": desc, "icon": icon, "days": days, "updated": time.strftime("%H:%M")}


def weather_error_text(e):
    """Loi lay thoi tiet -> cau ngan, hien tren dien thoai."""
    if isinstance(e, urllib.error.HTTPError):
        return f"Open-Meteo trả lỗi HTTP {e.code}"
    reason = e.reason if isinstance(e, urllib.error.URLError) else e
    if isinstance(reason, (TimeoutError, socket.timeout)) or "timed out" in str(reason):
        return "quá giờ khi kết nối Open-Meteo (mạng của PC chậm hoặc chặn HTTPS)"
    if isinstance(reason, socket.gaierror):
        return "không phân giải được api.open-meteo.com (mạng/DNS của PC)"
    if isinstance(reason, OSError):
        return f"lỗi mạng của PC: {reason.strerror or reason}"
    return f"{type(e).__name__}: {e}"


class Weather:
    """Lay thoi tiet o thread rieng; loi mang thi giu so lieu cu va thu lai sau.
    refresh() danh thuc thread de lay ngay; chu ky tu dong tinh lai tu lan lay gan nhat."""

    def __init__(self):
        self.data = None
        self.error = ""
        self.gen = 0                 # so lan lay xong (ca thanh cong lan loi)
        self.last = 0.0              # monotonic luc lay xong gan nhat
        self.wake = False
        self.cond = threading.Condition()

    def start(self):
        threading.Thread(target=self._loop, daemon=True).start()

    def _loop(self):
        while True:
            try:
                data, err, wait = fetch_weather(), "", WEATHER_SEC
            except Exception as e:          # mang chua san sang, API loi, du lieu la...
                print(f"weather: loi {e!r}, thu lai sau {WEATHER_RETRY_SEC}s", flush=True)
                data, err, wait = None, weather_error_text(e), WEATHER_RETRY_SEC
            with self.cond:
                if data is not None:
                    self.data = data
                self.error = err
                self.last = time.monotonic()
                self.gen += 1
                self.wake = False            # yeu cau den trong luc dang lay: lan nay da dap ung
                self.cond.notify_all()
                self.cond.wait_for(lambda: self.wake, timeout=wait)
                self.wake = False

    def refresh(self, timeout=15.0):
        """Lay thoi tiet ngay. Tra ve (ok, loi). Vua lay < WEATHER_MIN_GAP giay thi tra ket qua do."""
        with self.cond:
            if self.gen and time.monotonic() - self.last < WEATHER_MIN_GAP:
                return not self.error, self.error
            gen = self.gen
            self.wake = True
            self.cond.notify_all()
            if not self.cond.wait_for(lambda: self.gen != gen, timeout):
                return False, f"Open-Meteo khong tra loi trong {timeout:.0f} giay"
            ok, err = not self.error, self.error
        print(f"weather: lam moi theo yeu cau -> {'ok' if ok else err}", flush=True)
        return ok, err


WEATHER = Weather()


# ====================================================================== Thong tin tinh
def cpu_name():
    """Ten CPU gon: "13th Gen Intel(R) Core(TM) i5-13400F" -> "Intel Core i5-13400F"."""
    for line in read("/proc/cpuinfo").splitlines():
        if line.startswith("model name"):
            n = line.split(":", 1)[1]
            n = re.sub(r"\((R|TM|tm)\)|@.*$|\b\d+(st|nd|rd|th) Gen\b|\b\d+-Core\b|\bProcessor\b|\bCPU\b",
                       " ", n)
            return " ".join(n.split())
    return os.uname().machine


def ram_name():
    """Vd "Kingston DDR4-3200 2×16GB", tu co so du lieu udev (SMBIOS), khong can root."""
    try:
        txt = subprocess.run(["udevadm", "info", "-q", "property", "-p", "/sys/devices/virtual/dmi/id"],
                             capture_output=True, text=True, timeout=3).stdout
    except (OSError, subprocess.SubprocessError):
        return ""
    slots = {}
    for line in txt.splitlines():
        m = re.match(r"MEMORY_DEVICE_(\d+)_(\w+)=(.*)", line)
        if m:
            slots.setdefault(m.group(1), {})[m.group(2)] = m.group(3).strip()
    mods = [d for d in slots.values() if d.get("SIZE", "0").isdigit() and int(d.get("SIZE", "0")) > 0]
    if not mods:
        return ""

    def common(key):
        vals = {d.get(key, "") for d in mods}
        v = vals.pop() if len(vals) == 1 else ""
        return "" if v in ("", "Unknown", "Not Specified") else v

    speed = common("CONFIGURED_SPEED_MTS") or common("SPEED_MTS")
    kind = common("TYPE")
    sizes = {int(d["SIZE"]) // 2**30 for d in mods}
    size = (f"{len(mods)}×{sizes.pop()}GB" if len(sizes) == 1
            else f"{sum(int(d['SIZE']) for d in mods) // 2**30}GB")
    parts = [common("MANUFACTURER"), f"{kind}-{speed}" if kind and speed else kind, size]
    return " ".join(p for p in parts if p)


STATIC = {
    "cores": os.cpu_count(),
    "cpu_name": cpu_name(),
    "ram_name": ram_name(),
}


# ====================================================================== Bo thu thap nen
class Collector:
    """Do lien tuc o thread nen; request chi doc ban chup co san -> tra loi tuc thi."""

    def __init__(self):
        self.lock = threading.Lock()
        self.fresh = threading.Condition(self.lock)   # bao cho WebSocket khi co mau moi
        self.seq = 0
        self.snapshot = b"{}"
        self.slow = {"gpus": [], "ips": {}, "phys": set(), "main": ""}

    def start(self):
        threading.Thread(target=self._slow_loop, daemon=True).start()
        threading.Thread(target=self._fast_loop, daemon=True).start()

    def _slow_loop(self):
        while True:
            data = {"gpus": gpu_info(), "ips": ipv4_addrs(),
                    "phys": physical_ifaces(), "main": default_iface()}
            with self.lock:
                self.slow = data
            time.sleep(SLOW_SEC)

    def _fast_loop(self):
        prev_cpu, prev_net, prev_t = cpu_times(), net_bytes(), time.monotonic()
        while True:
            time.sleep(SAMPLE_SEC)
            now_cpu, now_net, now_t = cpu_times(), net_bytes(), time.monotonic()
            dt = max(now_t - prev_t, 1e-3)

            usage = cpu_usage(prev_cpu, now_cpu)
            cores = [usage[k] for k in sorted((k for k in usage if k != "cpu"),
                                              key=lambda s: int(s[3:]))]
            with self.lock:
                slow = self.slow

            net = []
            for name, (rx, tx) in now_net.items():
                if name in prev_net:
                    net.append({"iface": name, "ip": slow["ips"].get(name, ""),
                                "rx": max(0.0, (rx - prev_net[name][0]) / dt),
                                "tx": max(0.0, (tx - prev_net[name][1]) / dt)})
            # interface co IP + nhieu luu luong len truoc
            net.sort(key=lambda n: (n["ip"] == "", -(n["rx"] + n["tx"])))
            # tong cac card that (app ve 1 bieu do chung)
            tot = [n for n in net if n["iface"] in slow["phys"]] or net
            main = slow["main"]
            net_total = {"rx": sum(n["rx"] for n in tot), "tx": sum(n["tx"] for n in tot),
                         "ifaces": [n["iface"] for n in tot],
                         "main": main, "ip": slow["ips"].get(main, "")}

            uptime = float(read("/proc/uptime", "0").split()[0])
            load = [float(x) for x in read("/proc/loadavg", "0 0 0").split()[:3]]

            snap = dict(STATIC)
            snap.update({
                "time": time.strftime("%H:%M:%S"),
                "date": time.strftime("%d/%m/%Y"),
                "uptime": uptime,
                "load": load,
                "cpu": usage.get("cpu", 0.0),
                "cpu_cores": cores,
                "cpu_freq": cpu_freq_mhz(),
                "cpu_temp": cpu_temp(),
                "mem": memory(),
                "net": net[:4],
                "net_total": net_total,
                "gpus": slow["gpus"],
                "weather": WEATHER.data,
            })
            body = json.dumps(snap, separators=(",", ":")).encode()
            with self.lock:
                self.snapshot = body
                self.seq += 1
                self.fresh.notify_all()
            prev_cpu, prev_net, prev_t = now_cpu, now_net, now_t

    def get(self):
        with self.lock:
            return self.snapshot

    def wait_next(self, seq, timeout):
        """Cho mau moi hon `seq`. Tra ve (seq, body); het gio thi tra lai mau cu."""
        with self.fresh:
            self.fresh.wait_for(lambda: self.seq != seq, timeout)
            return self.seq, self.snapshot


COLLECTOR = Collector()


# ================================================================= WebSocket
WS_GUID = b"258EAFA5-E914-47DA-95CA-C5AB0DC11B65"


def ws_frame(opcode, payload=b""):
    """Frame tu server: FIN=1, khong mask."""
    n = len(payload)
    if n < 126:
        head = struct.pack("!BB", 0x80 | opcode, n)
    elif n < 65536:
        head = struct.pack("!BBH", 0x80 | opcode, 126, n)
    else:
        head = struct.pack("!BBQ", 0x80 | opcode, 127, n)
    return head + payload


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("client dong ket noi")
        buf += chunk
    return buf


def ws_read(sock):
    """Doc 1 frame tu client (luon co mask). Tra ve (opcode, payload)."""
    b0, b1 = recv_exact(sock, 2)
    n = b1 & 0x7F
    if n == 126:
        n = struct.unpack("!H", recv_exact(sock, 2))[0]
    elif n == 127:
        n = struct.unpack("!Q", recv_exact(sock, 8))[0]
    if n > 4096:
        raise ConnectionError("frame qua lon")
    mask = recv_exact(sock, 4) if b1 & 0x80 else b"\0\0\0\0"
    data = recv_exact(sock, n)
    return b0 & 0x0F, bytes(c ^ mask[i % 4] for i, c in enumerate(data))


# ====================================================== bao app khi PC tat may
WS_CLIENTS = {}                      # socket WebSocket dang mo -> lock gui (thread handler va SIGTERM cung gui)
WS_CLIENTS_LOCK = threading.Lock()
REBOOT_TARGETS = {"reboot.target", "kexec.target", "soft-reboot.target"}
POWEROFF_TARGETS = {"poweroff.target", "halt.target"}


def _run(cmd):
    try:
        return subprocess.run(cmd, capture_output=True, text=True, timeout=2).stdout
    except Exception:
        return ""


def shutdown_kind():
    """Goi luc nhan SIGTERM: 'poweroff' (dang tat may), 'reboot', hoac None (chi dung/khoi dong lai service)."""
    test = os.environ.get("SYSINFO_TEST_SHUTDOWN", "").strip()
    if test:
        return test
    # Luc dang tat may, job poweroff.target / reboot.target dang cho trong hang doi cua systemd
    units = {line.split()[1] for line in _run(["systemctl", "list-jobs", "--no-legend", "--plain"]).splitlines()
             if len(line.split()) > 1}
    if units & REBOOT_TARGETS:
        return "reboot"
    if units & POWEROFF_TARGETS:
        return "poweroff"
    if _run(["systemctl", "is-system-running"]).strip() == "stopping":
        return "poweroff"            # dang tat ma khong doc duoc job: coi nhu tat may
    return None


def notify_poweroff():
    """Gui frame dong (1001 "poweroff") cho moi app dang noi. Tra ve so app da bao."""
    with WS_CLIENTS_LOCK:
        clients = list(WS_CLIENTS.items())
    sent = 0
    for sock, lock in clients:
        if not lock.acquire(timeout=1):
            continue
        try:
            sock.sendall(ws_frame(0x8, struct.pack("!H", 1001) + b"poweroff"))
            sock.shutdown(socket.SHUT_WR)    # FIN sau frame dong; handler gui tiep se loi va thoat
            sent += 1
        except OSError:
            pass
        finally:
            lock.release()
    if sent:
        time.sleep(0.5)                      # cho goi tin roi khoi PC truoc khi process thoat
    return sent


def on_sigterm(signum, frame):
    kind = shutdown_kind()
    if kind == "poweroff":
        n = notify_poweroff()
        print(f"sysinfo: PC dang tat may -> da bao {n} app tat man hinh", flush=True)
    else:
        print(f"sysinfo: nhan SIGTERM ({'PC khoi dong lai' if kind == 'reboot' else 'dung service'}), "
              f"khong bao app", flush=True)
    raise SystemExit(0)


# ====================================================================== HTTP
class Handler(BaseHTTPRequestHandler):
    server_version = "sysinfo/2.0"
    protocol_version = "HTTP/1.0"     # app gui "Connection: close", giu don gian

    def log_message(self, fmt, *args):
        pass                          # khong ghi log moi giay vao journal

    def _send(self, code, body, ctype="application/json; charset=utf-8"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        ip = self.client_address[0]
        if ALLOW and not any(ip.startswith(p) for p in ALLOW):
            return self._send(403, b'{"error":"forbidden"}')
        if self.path.split("?", 1)[0] != "/api/weather/refresh":
            return self._send(404, b'{"error":"not found"}')
        ok, err = WEATHER.refresh()
        w = WEATHER.data or {}
        self._send(200, json.dumps({"ok": ok, "updated": w.get("updated", ""), "error": err}).encode())

    def do_GET(self):
        ip = self.client_address[0]
        if ALLOW and not any(ip.startswith(p) for p in ALLOW):
            return self._send(403, b'{"error":"forbidden"}')
        path = self.path.split("?", 1)[0]
        if path == "/ws" and "websocket" in self.headers.get("Upgrade", "").lower():
            return self._websocket()
        if path == "/api/stats":
            return self._send(200, COLLECTOR.get())
        if path == "/":
            return self._send(200, json.dumps(
                {"service": "sysinfo", "api": "/api/stats", "ws": "/ws"}).encode())
        self._send(404, b'{"error":"not found"}')

    def _websocket(self):
        key = self.headers.get("Sec-WebSocket-Key", "").strip()
        if not key:
            return self._send(400, b'{"error":"thieu Sec-WebSocket-Key"}')
        accept = base64.b64encode(hashlib.sha1(key.encode() + WS_GUID).digest())
        self.wfile.write(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                         b"Connection: Upgrade\r\nSec-WebSocket-Accept: " + accept + b"\r\n\r\n")
        sock = self.connection
        sock.settimeout(10)
        # rut cap / PC cua dien thoai tat ngang: du lieu khong duoc ACK 10 giay -> huy ket noi
        if hasattr(socket, "TCP_USER_TIMEOUT"):
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_USER_TIMEOUT, 10000)
        seq = -1
        lock = threading.Lock()
        with WS_CLIENTS_LOCK:
            WS_CLIENTS[sock] = lock

        def send(frame):
            with lock:
                sock.sendall(frame)

        try:
            while True:
                seq, body = COLLECTOR.wait_next(seq, SAMPLE_SEC * 3)
                send(ws_frame(0x1, body))
                while select.select([sock], [], [], 0)[0]:     # frame tu client (ping/close)
                    op, data = ws_read(sock)
                    if op == 0x8:
                        send(ws_frame(0x8, data[:2]))
                        return
                    if op == 0x9:
                        send(ws_frame(0xA, data))
        except (OSError, ConnectionError):
            pass                       # app dong / mat ket noi
        finally:
            with WS_CLIENTS_LOCK:
                WS_CLIENTS.pop(sock, None)
            self.close_connection = True


def main():
    COLLECTOR.start()
    WEATHER.start()
    srv = ThreadingHTTPServer((BIND, PORT), Handler)
    srv.daemon_threads = True
    signal.signal(signal.SIGTERM, on_sigterm)
    print(f"sysinfo: API http://{BIND}:{PORT}/api/stats, ws://{BIND}:{PORT}/ws"
          f"  (allow={ALLOW or 'all'})", flush=True)
    for name, ip in ipv4_addrs().items():
        print(f"  {name:<16} {ip}", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()