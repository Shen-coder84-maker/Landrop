#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Windows 端本地联调：起两个实例，验证 发现 / 发送 / 接收 / 文件操作"""
import json
import os
import subprocess
import sys
import time
import urllib.request
import urllib.error

ROOT = os.path.dirname(os.path.abspath(__file__))
A_DIR = os.path.join(ROOT, "_test_recv_A")
B_DIR = os.path.join(ROOT, "_test_recv_B")
for d in (A_DIR, B_DIR):
    os.makedirs(d, exist_ok=True)


def call(url, data=None, headers=None, method=None, timeout=30):
    req = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))


def start(port, name, rdir):
    env = dict(os.environ, LANDROP_PORT=str(port), LANDROP_NAME=name,
               LANDROP_DIR=rdir, LANDROP_HEADLESS="1",
               APPDATA=os.path.join(ROOT, "_test_appdata"))
    p = subprocess.Popen([sys.executable, os.path.join(ROOT, "app.py")], env=env,
                         stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    return p


def wait_ready(port, tries=40):
    for _ in range(tries):
        try:
            return call("http://127.0.0.1:%d/api/info" % port, timeout=1)
        except Exception:
            time.sleep(0.25)
    raise SystemExit("instance %d not ready" % port)


def main():
    a = start(39231, "PC-A", A_DIR)
    b = start(39232, "PC-B", B_DIR)
    fails = []
    try:
        ia = wait_ready(39231)
        ib = wait_ready(39232)
        print("[ok] A info:", ia)
        print("[ok] B info:", ib)

        st = call("http://127.0.0.1:39231/api/state")
        print("[ok] A state:", st["name"], st["ip"], st["port"])

        # 发现（UDP）
        devs = call("http://127.0.0.1:39231/api/scan", data=b"", method="POST")["devices"]
        print("[ok] scan found:", [(d["name"], d["port"]) for d in devs])
        if not any(d["port"] == 39232 for d in devs):
            fails.append("discovery 未发现 39232 实例")

        # 发送文件 A -> B
        payload = os.urandom(3 * 1024 * 1024 + 12345)  # ~3MB 随机内容
        prep = call("http://127.0.0.1:39231/api/prepare",
                    data=json.dumps({"ip": "127.0.0.1", "port": 39232,
                                     "name": "测试文件.bin", "size": len(payload)}).encode(),
                    headers={"Content-Type": "application/json"})
        txid = prep["txid"]
        t0 = time.time()
        r = call("http://127.0.0.1:39231/api/put?txid=" + txid, data=payload,
                 headers={"Content-Type": "application/octet-stream"}, timeout=120)
        dt = time.time() - t0
        if not r.get("ok"):
            fails.append("发送失败: %r" % r)
        tx = call("http://127.0.0.1:39231/api/tx?txid=" + txid)
        print("[ok] sent %d bytes in %.2fs (%.1f MB/s), tx=%s" % (len(payload), dt, len(payload) / dt / 1048576, tx["state"]))

        # B 侧校验字节一致
        target = os.path.join(B_DIR, "测试文件.bin")
        if not os.path.exists(target):
            fails.append("B 未收到文件")
        else:
            got = open(target, "rb").read()
            if got != payload:
                fails.append("文件内容不一致 %d vs %d" % (len(got), len(payload)))
            else:
                print("[ok] bytes match:", len(got))

        # 重名文件应自动改名
        r2 = call("http://127.0.0.1:39231/api/prepare",
                  data=json.dumps({"ip": "127.0.0.1", "port": 39232, "name": "测试文件.bin", "size": 10}).encode(),
                  headers={"Content-Type": "application/json"})
        call("http://127.0.0.1:39231/api/put?txid=" + r2["txid"], data=b"0123456789",
             headers={"Content-Type": "application/octet-stream"})
        names = [f["name"] for f in call("http://127.0.0.1:39232/api/files")["files"]]
        print("[ok] B files:", names)
        if len(names) != 2:
            fails.append("重名文件未自动改名: %r" % names)

        # 非法文件名清洗
        r3 = call("http://127.0.0.1:39231/api/prepare",
                  data=json.dumps({"ip": "127.0.0.1", "port": 39777, "name": "x", "size": 1}).encode(),
                  headers={"Content-Type": "application/json"})
        try:
            call("http://127.0.0.1:39231/api/put?txid=" + r3["txid"], data=b"a",
                 headers={"Content-Type": "application/octet-stream"}, timeout=10)
            fails.append("目标不可达时应报错")
        except urllib.error.HTTPError as e:
            print("[ok] unreachable target -> HTTP %s" % e.code)

        # 本地文件操作
        fid = "测试文件.bin"
        r4 = call("http://127.0.0.1:39232/api/file/action",
                  data=json.dumps({"action": "delete", "id": "测试文件 (1).bin"}).encode(),
                  headers={"Content-Type": "application/json"})
        print("[ok] delete:", r4)
        r5 = call("http://127.0.0.1:39232/api/file/action",
                  data=json.dumps({"action": "delete", "id": fid}).encode(),
                  headers={"Content-Type": "application/json"})
        print("[ok] delete2:", r5, "left:", call("http://127.0.0.1:39232/api/files")["files"])

        # 配置保存
        r6 = call("http://127.0.0.1:39232/api/config",
                  data=json.dumps({"name": "PC-B2"}).encode(),
                  headers={"Content-Type": "application/json"})
        print("[ok] config:", r6["state"]["name"])

        # 静态页面
        with urllib.request.urlopen("http://127.0.0.1:39231/", timeout=5) as r:
            html = r.read().decode("utf-8")
        print("[ok] webui bytes:", len(html), "title ok:", "LanDrop" in html)
    finally:
        for p in (a, b):
            p.terminate()
    print("\n==== RESULT:", "PASS" if not fails else "FAIL")
    for f in fails:
        print("  -", f)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
