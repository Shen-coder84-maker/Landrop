#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""LanDrop 局域网快传 - Windows 端（免安装，托盘常驻）"""
import os
import sys
import json
import time
import uuid
import shutil
import socket
import struct
import ctypes
import getpass
import logging
import threading
import subprocess
import urllib.parse
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from ctypes import wintypes

APP_ID = "LanDrop"
HTTP_PORT = 39221
UDP_PORT = 39222
MCAST_GRP = "239.255.42.99"
PROTO = 1

APPDATA = os.environ.get("APPDATA") or os.path.expanduser("~")
BASE_DIR = os.path.join(APPDATA, "LanDrop")
CONFIG_PATH = os.path.join(BASE_DIR, "config.json")
LOG_PATH = os.path.join(BASE_DIR, "landrop.log")
HOME = os.path.expanduser("~")

os.makedirs(BASE_DIR, exist_ok=True)
logging.basicConfig(
    filename=LOG_PATH,
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(message)s",
)
log = logging.getLogger(APP_ID)


def resource_path(name):
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, name)


def exe_path():
    if getattr(sys, "frozen", False):
        return sys.executable
    return os.path.abspath(__file__)


# ---------------------------------------------------------------- config
DEFAULT_CONFIG = {
    "name": socket.gethostname(),
    "receive_dir": os.path.join(HOME, "Downloads", "LanDrop"),
    "port": HTTP_PORT,
    "autostart": False,
}

_cfg_lock = threading.Lock()
_cfg = {}


def load_config():
    cfg = dict(DEFAULT_CONFIG)
    try:
        with open(CONFIG_PATH, "r", encoding="utf-8") as f:
            cfg.update(json.load(f) or {})
    except Exception:
        pass
    # 便于多实例/联调的调试覆盖
    if os.environ.get("LANDROP_PORT"):
        cfg["port"] = int(os.environ["LANDROP_PORT"])
    if os.environ.get("LANDROP_DIR"):
        cfg["receive_dir"] = os.environ["LANDROP_DIR"]
    if os.environ.get("LANDROP_NAME"):
        cfg["name"] = os.environ["LANDROP_NAME"]
    with _cfg_lock:
        _cfg.clear()
        _cfg.update(cfg)
    return _cfg


def save_config():
    with _cfg_lock:
        data = dict(_cfg)
    try:
        with open(CONFIG_PATH, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
    except Exception as e:
        log.warning("save config failed: %s", e)


def cfg_get(key, default=None):
    with _cfg_lock:
        return _cfg.get(key, default)


# ---------------------------------------------------------------- helpers
def human_name_fix(name):
    name = (name or "").replace("\\", "/").split("/")[-1]
    bad = '<>:"/\\|?*'
    name = "".join("_" if c in bad else c for c in name if ord(c) >= 32)
    name = name.strip().strip(".")
    if not name:
        name = "file_" + time.strftime("%Y%m%d_%H%M%S")
    if len(name) > 180:
        root, ext = os.path.splitext(name)
        name = root[: 180 - len(ext)] + ext
    return name


def unique_path(directory, name):
    target = os.path.join(directory, name)
    if not os.path.exists(target):
        return target
    root, ext = os.path.splitext(name)
    i = 1
    while True:
        cand = os.path.join(directory, "%s (%d)%s" % (root, i, ext))
        if not os.path.exists(cand):
            return cand
        i += 1


def local_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def read_exact(rfile, size, chunk=262144):
    while size > 0:
        n = min(chunk, size)
        data = rfile.read(n)
        if not data:
            break
        size -= len(data)
        yield data


# ---------------------------------------------------------------- transfer state
TX = {}
TX_LOCK = threading.Lock()


def tx_new(name, ip, port, size):
    txid = uuid.uuid4().hex[:12]
    with TX_LOCK:
        TX[txid] = {
            "id": txid,
            "name": name,
            "target": "%s:%s" % (ip, port),
            "size": size,
            "sent": 0,
            "state": "wait",
            "error": "",
            "started": time.time(),
        }
    return txid


def tx_update(txid, **kw):
    with TX_LOCK:
        if txid in TX:
            TX[txid].update(kw)


def tx_get(txid):
    with TX_LOCK:
        return dict(TX.get(txid) or {})


# ---------------------------------------------------------------- HTTP server
class Handler(BaseHTTPRequestHandler):
    server_version = "LanDrop/1.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    # -- output helpers
    def _json(self, obj, code=200):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _html(self, text):
        body = text.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _query(self):
        raw = urllib.parse.urlparse(self.path).query
        return {k: v[0] for k, v in urllib.parse.parse_qs(raw).items()}

    # ------------------------------------------------------------ GET
    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        try:
            if path in ("/", "/index.html"):
                self._html(read_webui())
            elif path == "/api/info":
                self._json(device_info())
            elif path == "/api/state":
                self._json(state_payload())
            elif path == "/api/files":
                self._json({"files": list_received()})
            elif path == "/api/tx":
                self._json(tx_get(self._query().get("txid", "")))
            elif path == "/api/log":
                try:
                    with open(LOG_PATH, "r", encoding="utf-8", errors="replace") as f:
                        tail = f.readlines()[-200:]
                except Exception:
                    tail = []
                self._json({"log": "".join(tail)})
            else:
                self._json({"ok": False, "error": "not found"}, 404)
        except (BrokenPipeError, ConnectionResetError):
            pass
        except Exception as e:
            log.exception("GET %s failed", path)
            try:
                self._json({"ok": False, "error": str(e)}, 500)
            except Exception:
                pass

    # ------------------------------------------------------------ POST
    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        q = self._query()
        try:
            if path == "/api/scan":
                self._json({"devices": discover_devices()})
            elif path == "/api/prepare":
                self._handle_prepare()
            elif path == "/api/put":
                self._handle_put(q)
            elif path == "/api/upload":
                self._handle_upload(q)
            elif path == "/api/file/action":
                self._handle_file_action()
            elif path == "/api/config":
                self._handle_config()
            elif path == "/api/pickdir":
                self._json({"path": pick_folder() or ""})
            elif path == "/api/firewall":
                self._json({"ok": True, "elevated": open_firewall()})
            elif path == "/api/reveal-dir":
                open_receive_dir()
                self._json({"ok": True})
            elif path == "/api/quit":
                self._json({"ok": True})
                threading.Timer(0.3, quit_app).start()
            else:
                self._json({"ok": False, "error": "not found"}, 404)
        except (BrokenPipeError, ConnectionResetError):
            pass
        except Exception as e:
            log.exception("POST %s failed", path)
            try:
                self._json({"ok": False, "error": str(e)}, 500)
            except Exception:
                pass

    # -- small json body
    def _read_json(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0:
            return {}
        try:
            return json.loads(self.rfile.read(n).decode("utf-8") or "{}")
        except Exception:
            return {}

    # ------------------------------------------------------------ send out
    def _handle_prepare(self):
        data = self._read_json()
        ip = str(data.get("ip") or "").strip()
        port = int(data.get("port") or HTTP_PORT)
        name = human_name_fix(data.get("name") or "")
        size = int(data.get("size") or 0)
        if not ip or size <= 0:
            self._json({"ok": False, "error": "参数不完整"}, 400)
            return
        self._json({"ok": True, "txid": tx_new(name, ip, port, size)})

    def _handle_put(self, q):
        txid = q.get("txid", "")
        tx = tx_get(txid)
        if not tx:
            self._json({"ok": False, "error": "任务不存在"}, 400)
            return
        ip, port = tx["target"].split(":")
        total = int(self.headers.get("Content-Length") or tx["size"])
        tx_update(txid, state="run", size=total)
        conn = None
        try:
            conn = http.client.HTTPConnection(ip, int(port), timeout=120)
            conn.putrequest("POST", "/api/upload?name=" + urllib.parse.quote(tx["name"]))
            conn.putheader("Content-Type", "application/octet-stream")
            conn.putheader("Content-Length", str(total))
            conn.putheader("X-From", urllib.parse.quote(cfg_get("name", "")))
            conn.putheader("X-From-IP", local_ip())
            conn.endheaders()
            sent = 0
            for chunk in read_exact(self.rfile, total):
                conn.send(chunk)
                sent += len(chunk)
                tx_update(txid, sent=sent)
            resp = conn.getresponse()
            body = resp.read()
            if resp.status != 200:
                raise IOError("远端返回 %s %s" % (resp.status, body[:120].decode("utf-8", "ignore")))
            tx_update(txid, state="done", sent=total)
            self._json({"ok": True, "sent": total})
            log.info("sent %s (%d bytes) -> %s", tx["name"], total, tx["target"])
        except Exception as e:
            tx_update(txid, state="error", error=str(e))
            log.warning("send failed %s: %s", tx["name"], e)
            self._json({"ok": False, "error": str(e)}, 500)
        finally:
            if conn is not None:
                try:
                    conn.close()
                except Exception:
                    pass

    # ------------------------------------------------------------ receive in
    def _handle_upload(self, q):
        name = human_name_fix(q.get("name") or "file")
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0:
            self._json({"ok": False, "error": "缺少 Content-Length"}, 400)
            return
        folder = ensure_receive_dir()
        target = unique_path(folder, name)
        tmp = target + ".part"
        started = time.time()
        got = 0
        try:
            with open(tmp, "wb") as f:
                for chunk in read_exact(self.rfile, n):
                    f.write(chunk)
                    got += len(chunk)
            if got != n:
                raise IOError("接收字节不完整 %d/%d" % (got, n))
            os.replace(tmp, target)
            src = urllib.parse.unquote(self.headers.get("X-From", "") or "其他设备").replace("+", " ")
            log.info("recv %s (%d bytes) from %s", os.path.basename(target), got, src)
            notify_received(os.path.basename(target), got)
            self._json({"ok": True, "saved": os.path.basename(target), "size": got,
                        "elapsed": round(time.time() - started, 2)})
        except Exception as e:
            log.warning("recv failed: %s", e)
            try:
                if os.path.exists(tmp):
                    os.remove(tmp)
            except Exception:
                pass
            self._json({"ok": False, "error": str(e)}, 500)

    # ------------------------------------------------------------ local file ops
    def _handle_file_action(self):
        data = self._read_json()
        action = data.get("action")
        fid = data.get("id") or ""
        folder = cfg_get("receive_dir")
        path = os.path.join(folder, fid)
        if not fid or not os.path.isfile(path):
            self._json({"ok": False, "error": "文件不存在"}, 404)
            return
        if action == "open":
            os.startfile(path)  # noqa: S606
            self._json({"ok": True})
        elif action == "reveal":
            subprocess.Popen(["explorer", "/select,", os.path.normpath(path)])
            self._json({"ok": True})
        elif action == "delete":
            try:
                os.chmod(path, 0o600)
            except Exception:
                pass
            os.remove(path)
            self._json({"ok": True})
        elif action == "saveas":
            dest = pick_save_file(path)
            if not dest:
                self._json({"ok": False, "canceled": True})
                return
            shutil.copy2(path, dest)
            self._json({"ok": True, "path": dest})
        else:
            self._json({"ok": False, "error": "未知操作"}, 400)

    def _handle_config(self):
        data = self._read_json()
        if data.get("name"):
            with _cfg_lock:
                _cfg["name"] = str(data["name"])[:32]
        if data.get("receive_dir"):
            d = os.path.abspath(os.path.expanduser(str(data["receive_dir"])))
            with _cfg_lock:
                _cfg["receive_dir"] = d
            ensure_receive_dir()
        if "autostart" in data:
            enable_autostart(bool(data["autostart"]))
        save_config()
        self._json({"ok": True, "state": state_payload()})


# ---------------------------------------------------------------- data
def ensure_receive_dir():
    folder = cfg_get("receive_dir") or DEFAULT_CONFIG["receive_dir"]
    try:
        os.makedirs(folder, exist_ok=True)
    except Exception as e:
        log.warning("create receive dir failed: %s", e)
        folder = os.path.join(BASE_DIR, "Received")
        os.makedirs(folder, exist_ok=True)
        with _cfg_lock:
            _cfg["receive_dir"] = folder
    return folder


def list_received():
    folder = ensure_receive_dir()
    out = []
    try:
        for entry in os.scandir(folder):
            if not entry.is_file() or entry.name.endswith(".part"):
                continue
            try:
                st = entry.stat()
            except Exception:
                continue
            out.append({
                "id": entry.name,
                "name": entry.name,
                "size": st.st_size,
                "mtime": int(st.st_mtime),
            })
    except Exception as e:
        log.warning("list files failed: %s", e)
    out.sort(key=lambda x: x["mtime"], reverse=True)
    return out


def device_info():
    return {
        "id": "win-" + socket.gethostname(),
        "name": cfg_get("name") or DEFAULT_CONFIG["name"],
        "platform": "windows",
        "proto": PROTO,
        "app": "LanDrop",
    }


def state_payload():
    return {
        "name": cfg_get("name"),
        "ip": local_ip(),
        "port": cfg_get("port", HTTP_PORT),
        "receive_dir": ensure_receive_dir(),
        "autostart": is_autostart(),
        "platform": "windows",
        "host": socket.gethostname(),
    }


# ---------------------------------------------------------------- discovery
def _udp_responder(sock):
    while True:
        try:
            data, addr = sock.recvfrom(2048)
            if not data.startswith(b"LANDROP_SCAN"):
                continue
            payload = {"type": "landrop", "proto": PROTO}
            payload.update(device_info())
            payload["port"] = cfg_get("port", HTTP_PORT)
            payload["ip"] = local_ip()
            sock.sendto(json.dumps(payload, ensure_ascii=False).encode("utf-8"), addr)
        except OSError:
            break
        except Exception as e:
            log.warning("udp responder: %s", e)


def start_udp():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    try:
        sock.bind(("0.0.0.0", UDP_PORT))
    except OSError as e:
        log.warning("udp bind failed: %s", e)
        return None
    try:
        mreq = struct.pack("4s4s", socket.inet_aton(MCAST_GRP), socket.inet_aton("0.0.0.0"))
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
    except OSError as e:
        log.warning("multicast join failed: %s", e)
    t = threading.Thread(target=_udp_responder, args=(sock,), daemon=True)
    t.start()
    return sock


def discover_devices(timeout=1.4):
    me = local_ip()
    found = {}
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        s.settimeout(0.35)
        msg = b"LANDROP_SCAN:" + str(PROTO).encode()
        targets = {"255.255.255.255", MCAST_GRP}
        try:
            targets.add(subnet_broadcast(me))
        except Exception:
            pass
        for addr in targets:
            for _ in range(2):
                try:
                    s.sendto(msg, (addr, UDP_PORT))
                except OSError:
                    pass
        deadline = time.time() + timeout
        while time.time() < deadline:
            try:
                data, addr = s.recvfrom(4096)
            except socket.timeout:
                continue
            except OSError:
                break
            try:
                info = json.loads(data.decode("utf-8", "ignore"))
            except Exception:
                continue
            if info.get("type") != "landrop":
                continue
            ip = addr[0]
            # 本机同实例（IP + 端口）才过滤，允许同机多实例联调
            if ip == me and int(info.get("port") or 0) == int(cfg_get("port", HTTP_PORT)):
                continue
            info["ip"] = ip
            found[(info.get("id") or ip) + "@" + ip] = info
        s.close()
    except Exception as e:
        log.warning("discover failed: %s", e)
    return sorted(found.values(), key=lambda x: (x.get("platform") != "windows", x.get("name", "")))


def subnet_broadcast(ip):
    parts = ip.split(".")
    if len(parts) != 4:
        return "255.255.255.255"
    return ".".join(parts[:3] + ["255"])


# ---------------------------------------------------------------- shell integration
def pick_save_file(src_path):
    try:
        class OPENFILENAMEW(ctypes.Structure):
            _fields_ = [
                ("lStructSize", wintypes.DWORD), ("hwndOwner", wintypes.HWND),
                ("hInstance", wintypes.HINSTANCE), ("lpstrFilter", wintypes.LPCWSTR),
                ("lpstrCustomFilter", wintypes.LPWSTR), ("nMaxCustFilter", wintypes.DWORD),
                ("nFilterIndex", wintypes.DWORD), ("lpstrFile", wintypes.LPWSTR),
                ("nMaxFile", wintypes.DWORD), ("lpstrFileTitle", wintypes.LPWSTR),
                ("nMaxFileTitle", wintypes.DWORD), ("lpstrInitialDir", wintypes.LPCWSTR),
                ("lpstrTitle", wintypes.LPCWSTR), ("Flags", wintypes.DWORD),
                ("nFileOffset", wintypes.WORD), ("nFileExtension", wintypes.WORD),
                ("lpstrDefExt", wintypes.LPCWSTR), ("lCustData", wintypes.LPARAM),
                ("lpfnHook", ctypes.c_void_p), ("lpTemplateName", wintypes.LPCWSTR),
                ("pvReserved", ctypes.c_void_p), ("dwReserved", wintypes.DWORD),
                ("FlagsEx", wintypes.DWORD),
            ]

        buf = ctypes.create_unicode_buffer(os.path.basename(src_path), 1024)
        ofn = OPENFILENAMEW()
        ofn.lStructSize = ctypes.sizeof(OPENFILENAMEW)
        ofn.lpstrFile = ctypes.cast(buf, wintypes.LPWSTR)
        ofn.nMaxFile = 1024
        ofn.lpstrTitle = "另存为"
        ofn.lpstrInitialDir = cfg_get("receive_dir")
        ofn.Flags = 0x00000002 | 0x00000800 | 0x00000008  # OVERWRITEPROMPT|PATHMUSTEXIST|NOCHANGEDIR
        if ctypes.windll.comdlg32.GetSaveFileNameW(ctypes.byref(ofn)):
            return buf.value
        return ""
    except Exception as e:
        log.warning("saveas dialog failed: %s", e)
        return ""


def pick_folder():
    try:
        class BROWSEINFOW(ctypes.Structure):
            _fields_ = [
                ("hwndOwner", wintypes.HWND), ("pidlRoot", ctypes.c_void_p),
                ("pszDisplayName", wintypes.LPWSTR), ("lpszTitle", wintypes.LPCWSTR),
                ("ulFlags", wintypes.UINT), ("lpfn", ctypes.c_void_p),
                ("lParam", wintypes.LPARAM), ("iImage", ctypes.c_int),
            ]

        buf = ctypes.create_unicode_buffer(260)
        bi = BROWSEINFOW()
        bi.hwndOwner = None
        bi.pszDisplayName = ctypes.cast(buf, wintypes.LPWSTR)
        bi.lpszTitle = "选择接收文件夹"
        bi.ulFlags = 0x0001 | 0x0040  # RETURNONLYFSDIRS | EDITBOX
        ctypes.windll.ole32.CoInitialize(None)
        pidl = ctypes.windll.shell32.SHBrowseForFolderW(ctypes.byref(bi))
        if not pidl:
            return ""
        path = ctypes.create_unicode_buffer(260)
        ctypes.windll.shell32.SHGetPathFromIDListW(pidl, path)
        ctypes.windll.ole32.CoTaskMemFree(pidl)
        return path.value
    except Exception as e:
        log.warning("pick folder failed: %s", e)
        return ""


def open_receive_dir():
    try:
        os.startfile(ensure_receive_dir())  # noqa: S606
    except Exception as e:
        log.warning("open dir failed: %s", e)


RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"


def is_autostart():
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as k:
            val, _ = winreg.QueryValueEx(k, APP_ID)
            return bool(val)
    except Exception:
        return False


def enable_autostart(on):
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as k:
            if on:
                winreg.SetValueEx(k, APP_ID, 0, winreg.REG_SZ, '"%s"' % exe_path())
            else:
                try:
                    winreg.DeleteValue(k, APP_ID)
                except FileNotFoundError:
                    pass
        with _cfg_lock:
            _cfg["autostart"] = bool(on)
        save_config()
        log.info("autostart set to %s", on)
        return True
    except Exception as e:
        log.warning("autostart failed: %s", e)
        return False


def open_firewall():
    exe = exe_path()
    rules = [
        'netsh advfirewall firewall delete rule name="LanDrop" >nul 2>&1',
        'netsh advfirewall firewall add rule name="LanDrop" dir=in action=allow program="%s" enable=yes profile=private,domain' % exe,
        'netsh advfirewall firewall add rule name="LanDrop UDP" dir=in action=allow protocol=UDP localport=%d profile=private,domain' % UDP_PORT,
    ]
    cmd = " & ".join(rules)
    try:
        r = ctypes.windll.shell32.ShellExecuteW(None, "runas", "cmd.exe", '/c "%s"' % cmd, None, 0)
        return int(r) > 32
    except Exception as e:
        log.warning("firewall failed: %s", e)
        return False


def notify_received(name, size):
    """任务栏气泡提示（失败忽略）"""
    try:
        icon = tray_icon_ref.get("icon")
        if icon is not None:
            icon.notify("已接收：%s（%s）" % (name, fmt_size(size)), "LanDrop")
    except Exception:
        pass


def fmt_size(n):
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or unit == "TB":
            return ("%d %s" % (n, unit)) if unit == "B" else ("%.1f %s" % (n, unit))
        n /= 1024.0


# ---------------------------------------------------------------- webui serve
_webui_cache = {"html": None}


def read_webui():
    if _webui_cache["html"] is None:
        for cand in (resource_path("webui.html"), os.path.join(os.path.dirname(os.path.abspath(__file__)), "webui.html")):
            try:
                with open(cand, "r", encoding="utf-8") as f:
                    _webui_cache["html"] = f.read()
                break
            except Exception:
                continue
        if _webui_cache["html"] is None:
            _webui_cache["html"] = "<h1>LanDrop</h1><p>webui.html 缺失</p>"
    return _webui_cache["html"]


# ---------------------------------------------------------------- tray
tray_icon_ref = {}


def make_icon_image():
    from PIL import Image, ImageDraw
    size = 256
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([8, 8, size - 8, size - 8], radius=58, fill=(37, 99, 235, 255))
    # 上箭头（发送）
    d.rounded_rectangle([70, 150, 186, 172], radius=8, fill=(255, 255, 255, 255))
    d.polygon([(128, 52), (186, 112), (70, 112)], fill=(255, 255, 255, 255))
    # 下箭头（接收）
    d.rounded_rectangle([70, 186, 186, 204], radius=8, fill=(255, 255, 255, 200))
    return img


def open_ui():
    url = "http://127.0.0.1:%d/" % cfg_get("port", HTTP_PORT)
    for exe in (
        os.path.join(os.environ.get("ProgramFiles(x86)", ""), r"Microsoft\Edge\Application\msedge.exe"),
        os.path.join(os.environ.get("ProgramFiles", ""), r"Microsoft\Edge\Application\msedge.exe"),
        os.path.join(os.environ.get("LOCALAPPDATA", ""), r"Google\Chrome\Application\chrome.exe"),
        os.path.join(os.environ.get("ProgramFiles", ""), r"Google\Chrome\Application\chrome.exe"),
    ):
        if exe and os.path.isfile(exe):
            try:
                subprocess.Popen([exe, "--app=" + url, "--window-size=1120,780", "--window-position=220,120",
                                  "--disable-features=Translate,msSmartScreenProtection", "--no-first-run"])
                return
            except Exception:
                continue
    import webbrowser
    webbrowser.open(url)


def quit_app():
    icon = tray_icon_ref.get("icon")
    try:
        if icon is not None:
            icon.stop()
    except Exception:
        pass
    os._exit(0)


def run_tray():
    import pystray
    from pystray import Menu, MenuItem

    image = make_icon_image()
    icon_path = resource_path("icon.ico")
    if os.path.isfile(icon_path):
        try:
            from PIL import Image
            image = Image.open(icon_path)
        except Exception:
            pass

    def on_open(icon, item):
        threading.Thread(target=open_ui, daemon=True).start()

    def on_autostart(icon, item):
        enable_autostart(not is_autostart())
        icon.update_menu()

    menu = Menu(
        MenuItem("打开主界面", on_open, default=True),
        MenuItem("接收文件夹", lambda i, it: open_receive_dir()),
        MenuItem("复制本机地址", lambda i, it: copy_addr()),
        Menu.SEPARATOR,
        MenuItem("开机自动启动", on_autostart, checked=lambda it: is_autostart()),
        Menu.SEPARATOR,
        MenuItem("退出", lambda i, it: quit_app()),
    )
    icon = pystray.Icon(APP_ID, image, "LanDrop 局域网快传", menu)
    tray_icon_ref["icon"] = icon
    icon.run()


def copy_addr():
    try:
        addr = "http://%s:%d/" % (local_ip(), cfg_get("port", HTTP_PORT))
        subprocess.run("clip", input=addr.encode("utf-16le"), check=False, shell=True)
        log.info("copied addr %s", addr)
    except Exception:
        pass


# ---------------------------------------------------------------- main
def already_running(port):
    try:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=0.6)
        c.request("GET", "/api/info")
        r = c.getresponse()
        data = json.loads(r.read().decode("utf-8"))
        c.close()
        return data.get("app") == "LanDrop"
    except Exception:
        return False


def serve_http(port):
    for attempt in range(5):
        try:
            srv = ThreadingHTTPServer(("0.0.0.0", port), Handler)
            srv.daemon_threads = True
            srv.serve_forever()
            return
        except OSError as e:
            log.warning("bind %d failed: %s", port, e)
            time.sleep(0.5)
    log.error("http server could not start")


def main():
    load_config()
    ensure_receive_dir()
    port = int(cfg_get("port", HTTP_PORT))
    if already_running(port):
        open_ui()
        return
    log.info("starting LanDrop (port %d)", port)
    start_udp()
    threading.Thread(target=serve_http, args=(port,), daemon=True).start()
    time.sleep(0.35)
    if os.environ.get("LANDROP_HEADLESS"):
        while True:
            time.sleep(1)
    open_ui()
    run_tray()


if __name__ == "__main__":
    try:
        main()
    except Exception:
        log.exception("fatal")
        raise
