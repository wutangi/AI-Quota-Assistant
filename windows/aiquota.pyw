# -*- coding: utf-8 -*-
"""
AI额度悬浮助手（Windows 版）v1.0
像手机电池百分比一样的桌面悬浮球，显示 ChatGPT 剩余额度；
点开看 5 小时 / 每周两个窗口的剩余百分比和恢复倒计时。

纯 Python 标准库（tkinter），无第三方依赖，Python 3.10+。
登录走浏览器 PKCE 回环（同 Codex CLI 普通登录），令牌用 Windows DPAPI
加密后只存在本机 %APPDATA%\\AIQuota\\，只读额度、不消耗额度。
额度接口是非公开接口，官方改版可能失效。
"""
import base64
import hashlib
import json
import os
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer

ISSUER = "https://auth.openai.com"
BACKEND = "https://chatgpt.com/backend-api"
CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"  # Codex CLI 公开客户端 ID
UA = "ai-quota-float/1.0 (Windows)"
APP_DIR = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "AIQuota")
TOKEN_FILE = os.path.join(APP_DIR, "token.bin")
STATE_FILE = os.path.join(APP_DIR, "state.json")

# ---------------- DPAPI（Windows 本机加密） ----------------
def _dpapi(data: bytes, protect: bool) -> bytes:
    import ctypes
    from ctypes import wintypes

    class DATA_BLOB(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

    buf = ctypes.create_string_buffer(data, len(data))
    blob_in = DATA_BLOB(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char)))
    blob_out = DATA_BLOB()
    crypt32 = ctypes.windll.crypt32
    func = crypt32.CryptProtectData if protect else crypt32.CryptUnprotectData
    if not func(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out)):
        raise OSError("DPAPI 操作失败")
    try:
        return ctypes.string_at(blob_out.pbData, blob_out.cbData)
    finally:
        ctypes.windll.kernel32.LocalFree(blob_out.pbData)


def save_tokens(tok: dict):
    os.makedirs(APP_DIR, exist_ok=True)
    raw = json.dumps(tok).encode("utf-8")
    try:
        raw = b"DPAPI1" + _dpapi(raw, True)
    except Exception:
        raw = b"PLAIN1" + raw  # 非 Windows 调试环境兜底
    with open(TOKEN_FILE, "wb") as f:
        f.write(raw)


def load_tokens():
    try:
        raw = open(TOKEN_FILE, "rb").read()
    except OSError:
        return None
    try:
        if raw.startswith(b"DPAPI1"):
            raw = _dpapi(raw[6:], False)
        elif raw.startswith(b"PLAIN1"):
            raw = raw[6:]
        return json.loads(raw.decode("utf-8"))
    except Exception:
        return None


def clear_tokens():
    try:
        os.remove(TOKEN_FILE)
    except OSError:
        pass


# ---------------- HTTP ----------------
def http_json(method, url, payload=None, form=None, headers=None):
    data = None
    hdrs = {"User-Agent": UA, "Accept": "application/json"}
    if headers:
        hdrs.update(headers)
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    elif form is not None:
        data = urllib.parse.urlencode(form).encode("utf-8")
        hdrs["Content-Type"] = "application/x-www-form-urlencoded"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            text = resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")[:240]
        raise RuntimeError(f"HTTP {e.code}: {body}") from None
    return json.loads(text) if text.strip() else {}


def b64url(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode("ascii")


def jwt_payload(jwt: str):
    try:
        part = jwt.split(".")[1]
        part += "=" * (-len(part) % 4)
        return json.loads(base64.urlsafe_b64decode(part).decode("utf-8"))
    except Exception:
        return None


def save_token_response(tok, fallback_refresh=None):
    access = tok.get("access_token", "")
    refresh = tok.get("refresh_token", "") or (fallback_refresh or "")
    if not access:
        raise RuntimeError("登录返回里没有 access_token，请重新登录。")
    old = load_tokens() or {}
    account_id = old.get("account_id", "")
    email = old.get("email", "")
    plan = old.get("plan", "")
    claims = jwt_payload(tok.get("id_token", "")) or {}
    if claims.get("email"):
        email = claims["email"]
    for src in (claims, jwt_payload(access) or {}):
        auth = src.get("https://api.openai.com/auth") or {}
        account_id = auth.get("chatgpt_account_id") or account_id
        plan = auth.get("chatgpt_plan_type") or plan
    save_tokens({"access": access, "refresh": refresh, "account_id": account_id,
                 "email": email, "plan": plan, "saved_at": time.time()})


# ---------------- 浏览器 PKCE 登录 ----------------
def browser_login(on_done):
    """在后台线程跑：本地监听 1455/1457，打开浏览器，回调后换令牌。"""
    def run():
        server = None
        port = None
        for p in (1455, 1457):
            try:
                server = HTTPServer(("127.0.0.1", p), _CallbackHandler)
                port = p
                break
            except OSError:
                continue
        if server is None:
            on_done(False, "本地登录端口被占用，请关掉占用 1455 的应用后重试。")
            return
        verifier = b64url(secrets.token_bytes(64))
        challenge = b64url(hashlib.sha256(verifier.encode("ascii")).digest())
        state = b64url(secrets.token_bytes(32))
        redirect = f"http://localhost:{port}/auth/callback"
        server.login_state = state
        server.login_result = {}
        url = ISSUER + "/oauth/authorize?" + urllib.parse.urlencode({
            "response_type": "code", "client_id": CLIENT_ID,
            "redirect_uri": redirect,
            "scope": "openid profile email offline_access api.connectors.read api.connectors.invoke",
            "code_challenge": challenge, "code_challenge_method": "S256",
            "state": state, "id_token_add_organizations": "true",
            "codex_cli_simplified_flow": "true", "originator": "ai_quota_float",
        })
        webbrowser.open(url)
        server.timeout = 300
        deadline = time.time() + 300
        while time.time() < deadline and not server.login_result:
            server.handle_request()
        server.server_close()
        result = server.login_result
        if not result:
            on_done(False, "浏览器登录超时（5分钟），请重新登录。")
            return
        if result.get("error"):
            on_done(False, "浏览器登录被取消或失败：" + result["error"])
            return
        try:
            tok = http_json("POST", ISSUER + "/oauth/token", form={
                "grant_type": "authorization_code", "client_id": CLIENT_ID,
                "code": result["code"], "redirect_uri": redirect,
                "code_verifier": verifier,
            })
            save_token_response(tok)
            on_done(True, "登录成功")
        except Exception as e:
            on_done(False, str(e))

    threading.Thread(target=run, daemon=True).start()


class _CallbackHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path != "/auth/callback":
            self._html("等待登录回调…")
            return
        q = dict(urllib.parse.parse_qsl(parsed.query))
        if q.get("state") != self.server.login_state:
            self._html("登录状态校验失败，请回到 AI额度助手重试。")
            self.server.login_result = {"error": "state 校验失败"}
            return
        if q.get("error"):
            self._html("登录未完成，请回到 AI额度助手重试。")
            self.server.login_result = {"error": q["error"]}
            return
        self._html("登录成功！回到 AI额度助手查看额度。")
        self.server.login_result = {"code": q.get("code", "")}

    def _html(self, msg):
        body = ("<!doctype html><html><head><meta charset='utf-8'>"
                "<title>AI额度助手</title></head>"
                "<body style='font-family:sans-serif;background:#0b1220;color:#f1f5f9;"
                "display:flex;align-items:center;justify-content:center;height:100vh;margin:0'>"
                f"<h2>{msg}</h2></body></html>").encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


# ---------------- 额度读取 ----------------
def _refresh_if_needed(tok):
    claims = jwt_payload(tok["access"]) or {}
    exp = claims.get("exp", 0)
    stale = (exp - time.time() < 300) if exp else (time.time() - tok.get("saved_at", 0) > 8 * 86400)
    if not stale:
        return tok
    if not tok.get("refresh"):
        raise RuntimeError("登录已过期，请重新登录。")
    resp = http_json("POST", ISSUER + "/oauth/token", payload={
        "grant_type": "refresh_token", "client_id": CLIENT_ID,
        "refresh_token": tok["refresh"],
    })
    save_token_response(resp, fallback_refresh=tok["refresh"])
    return load_tokens()


def label_for(seconds):
    return {18000: "5小时额度", 604800: "每周额度", 86400: "每日额度"}.get(
        seconds,
        f"{seconds // 86400}天额度" if seconds and seconds % 86400 == 0 else
        f"{seconds // 3600}小时额度" if seconds and seconds % 3600 == 0 else "额度")


def _add_window(out, w, name=""):
    if not w or w.get("used_percent") is None:
        return
    seconds = int(w.get("limit_window_seconds") or 0)
    left = max(0, min(100, round(100 - float(w["used_percent"]))))
    reset_at = int(w.get("reset_at") or 0)
    if not reset_at and w.get("reset_after_seconds"):
        reset_at = int(time.time()) + int(w["reset_after_seconds"])
    label = label_for(seconds)
    out.append({"label": f"{name} · {label}" if name else label,
                "left": left, "reset_at": reset_at, "seconds": seconds})


def fetch_usage():
    tok = load_tokens()
    if not tok:
        raise RuntimeError("还没登录。")
    tok = _refresh_if_needed(tok)
    headers = {"Authorization": "Bearer " + tok["access"]}
    if tok.get("account_id"):
        headers["ChatGPT-Account-Id"] = tok["account_id"]
    raw = http_json("GET", BACKEND + "/wham/usage", headers=headers)
    windows, extra = [], []
    rate = raw.get("rate_limit") or {}
    _add_window(windows, rate.get("primary_window"))
    _add_window(windows, rate.get("secondary_window"))
    windows.sort(key=lambda w: w["seconds"] or 10 ** 9)
    for entry in raw.get("additional_rate_limits") or []:
        rl = entry.get("rate_limit") or {}
        _add_window(extra, rl.get("primary_window"), entry.get("limit_name", ""))
        _add_window(extra, rl.get("secondary_window"), entry.get("limit_name", ""))
    cr = raw.get("code_review_rate_limit") or {}
    _add_window(extra, cr.get("primary_window"), "Code Review")
    _add_window(extra, cr.get("secondary_window"), "Code Review")
    return {
        "plan": raw.get("plan_type") or tok.get("plan", ""),
        "email": tok.get("email", ""),
        "windows": windows, "extra": extra,
        "limit_reached": bool(rate.get("limit_reached")),
        "credits": (raw.get("credits") or {}).get("balance"),
        "reset_credits": (raw.get("rate_limit_reset_credits") or {}).get("available_count"),
        "updated_at": time.time(),
    }


def fmt_countdown(reset_at):
    if not reset_at:
        return ""
    diff = int(reset_at - time.time())
    if diff <= 0:
        return "已恢复"
    d, rem = divmod(diff, 86400)
    h, rem = divmod(rem, 3600)
    m, s = divmod(rem, 60)
    if d:
        return f"{d}天{h}小时后恢复"
    if h:
        return f"{h}小时{m}分后恢复"
    return f"{m}分{s}秒后恢复"


def fmt_clock(reset_at):
    if not reset_at:
        return ""
    lt = time.localtime(reset_at)
    today = time.localtime()
    if (lt.tm_year, lt.tm_yday) == (today.tm_year, today.tm_yday):
        prefix = "今天"
    elif lt.tm_yday == today.tm_yday + 1:
        prefix = "明天"
    else:
        prefix = "周" + "一二三四五六日"[lt.tm_wday]
    return f"{prefix} {lt.tm_hour:02d}:{lt.tm_min:02d}"


# ---------------- 界面 ----------------
BALL = 84
BG = "#17202a"
GREEN, AMBER, RED, GREY = "#2dd4a0", "#f5b544", "#f0564f", "#5b6b7c"


def color_for(left):
    if left is None:
        return GREY
    return GREEN if left > 40 else AMBER if left > 15 else RED


class App:
    def __init__(self):
        import tkinter as tk
        self.tk = tk
        self.snap = None
        self.status = "未登录" if not load_tokens() else "加载中…"
        self.panel = None

        root = tk.Tk()
        self.root = root
        root.overrideredirect(True)
        root.attributes("-topmost", True)
        try:
            root.attributes("-transparentcolor", "#010203")
            self.transparent = True
        except Exception:
            self.transparent = False
        x, y = self._load_pos(root)
        root.geometry(f"{BALL}x{BALL}+{x}+{y}")
        self.canvas = tk.Canvas(root, width=BALL, height=BALL,
                                bg="#010203" if self.transparent else BG,
                                highlightthickness=0)
        self.canvas.pack()
        self.canvas.bind("<ButtonPress-1>", self._press)
        self.canvas.bind("<B1-Motion>", self._drag)
        self.canvas.bind("<ButtonRelease-1>", self._release)
        self.canvas.bind("<Button-3>", self._menu)
        self.draw_ball()
        self.refresh_async()
        root.after(1000, self._tick)
        root.after(5 * 60 * 1000, self._auto_refresh)
        root.mainloop()

    # 位置记忆
    def _load_pos(self, root):
        try:
            s = json.load(open(STATE_FILE, encoding="utf-8"))
            return int(s["x"]), int(s["y"])
        except Exception:
            return root.winfo_screenwidth() - BALL - 24, 80

    def _save_pos(self):
        try:
            os.makedirs(APP_DIR, exist_ok=True)
            json.dump({"x": self.root.winfo_x(), "y": self.root.winfo_y()},
                      open(STATE_FILE, "w", encoding="utf-8"))
        except Exception:
            pass

    def bottleneck(self):
        if not self.snap or not self.snap["windows"]:
            return None
        return min(w["left"] for w in self.snap["windows"])

    def draw_ball(self):
        c = self.canvas
        c.delete("all")
        left = self.bottleneck()
        color = color_for(left)
        c.create_oval(2, 2, BALL - 2, BALL - 2, fill=BG, outline="")
        c.create_arc(7, 7, BALL - 7, BALL - 7, start=90, extent=-359,
                     style="arc", outline="#344454", width=5)
        if left is not None and left > 0:
            c.create_arc(7, 7, BALL - 7, BALL - 7, start=90,
                         extent=-359 * left / 100, style="arc",
                         outline=color, width=5)
        text = f"{left}%" if left is not None else "--"
        c.create_text(BALL / 2, BALL / 2 - 7, text=text, fill="white",
                      font=("Microsoft YaHei UI", 17, "bold"))
        c.create_text(BALL / 2, BALL / 2 + 15, text="AI额度", fill="#aabecd",
                      font=("Microsoft YaHei UI", 8))

    # 拖动 / 点击
    def _press(self, e):
        self._dx, self._dy = e.x, e.y
        self._moved = False

    def _drag(self, e):
        x = self.root.winfo_x() + e.x - self._dx
        y = self.root.winfo_y() + e.y - self._dy
        if abs(e.x - self._dx) + abs(e.y - self._dy) > 4:
            self._moved = True
        self.root.geometry(f"+{x}+{y}")

    def _release(self, e):
        self._save_pos()
        if not self._moved:
            self.toggle_panel()

    def _menu(self, e):
        tk = self.tk
        m = tk.Menu(self.root, tearoff=0)
        m.add_command(label="刷新额度", command=self.refresh_async)
        if load_tokens():
            m.add_command(label="退出登录", command=self.logout)
        else:
            m.add_command(label="登录 ChatGPT", command=self.login)
        m.add_separator()
        m.add_command(label="退出", command=self.root.destroy)
        m.tk_popup(e.x_root, e.y_root)

    # 面板
    def toggle_panel(self):
        if self.panel is not None:
            self.panel.destroy()
            self.panel = None
            return
        tk = self.tk
        p = tk.Toplevel(self.root)
        self.panel = p
        p.overrideredirect(True)
        p.attributes("-topmost", True)
        p.configure(bg=BG)
        x = min(self.root.winfo_x(), self.root.winfo_screenwidth() - 330)
        y = self.root.winfo_y() + BALL + 6
        if y > self.root.winfo_screenheight() - 380:
            y = self.root.winfo_y() - 386
        p.geometry(f"320x380+{max(0, x)}+{max(0, y)}")
        self.panel_body = tk.Frame(p, bg=BG)
        self.panel_body.pack(fill="both", expand=True, padx=16, pady=14)
        self.draw_panel()
        self.refresh_async()

    def draw_panel(self):
        if self.panel is None:
            return
        tk = self.tk
        for w in self.panel_body.winfo_children():
            w.destroy()
        body = self.panel_body
        plan = (self.snap or {}).get("plan", "")
        title = "ChatGPT 额度" + (f" · {plan}" if plan else "")
        tk.Label(body, text=title, bg=BG, fg="white",
                 font=("Microsoft YaHei UI", 13, "bold")).pack(anchor="w")
        tk.Label(body, text=self.status, bg=BG, fg="#aabecd",
                 font=("Microsoft YaHei UI", 9)).pack(anchor="w", pady=(2, 10))
        rows = []
        if self.snap:
            rows = self.snap["windows"] + self.snap["extra"]
        for w in rows:
            tk.Label(body, text=f"{w['label']}　剩余 {w['left']}%",
                     bg=BG, fg="white",
                     font=("Microsoft YaHei UI", 10)).pack(anchor="w")
            bar = tk.Canvas(body, width=288, height=8, bg="#344454",
                            highlightthickness=0)
            bar.pack(anchor="w", pady=(3, 2))
            if w["left"] > 0:
                bar.create_rectangle(0, 0, 288 * w["left"] / 100, 8,
                                     fill=color_for(w["left"]), outline="")
            sub = " · ".join(x for x in (fmt_countdown(w["reset_at"]),
                                         fmt_clock(w["reset_at"])) if x)
            if sub:
                tk.Label(body, text=sub, bg=BG, fg="#aabecd",
                         font=("Microsoft YaHei UI", 9)).pack(anchor="w", pady=(0, 8))
        if self.snap and self.snap.get("reset_credits"):
            tk.Label(body, text=f"可用重置次数：{self.snap['reset_credits']}",
                     bg=BG, fg="#aabecd",
                     font=("Microsoft YaHei UI", 9)).pack(anchor="w")
        btns = tk.Frame(body, bg=BG)
        btns.pack(side="bottom", fill="x")
        def btn(text, cmd):
            tk.Button(btns, text=text, command=cmd, bg="#243447", fg="white",
                      activebackground="#2e435c", activeforeground="white",
                      relief="flat", font=("Microsoft YaHei UI", 9),
                      padx=10, pady=4).pack(side="left", padx=(0, 8))
        if load_tokens():
            btn("刷新", self.refresh_async)
            btn("退出登录", self.logout)
        else:
            btn("登录 ChatGPT", self.login)
        btn("收起", self.toggle_panel)
        btn("关闭", self.root.destroy)

    # 动作
    def login(self):
        self.status = "已打开浏览器，登录并确认授权后自动回来…"
        self.draw_panel()
        def done(ok, msg):
            self.root.after(0, lambda: self._login_done(ok, msg))
        browser_login(done)

    def _login_done(self, ok, msg):
        self.status = msg
        if ok:
            self.refresh_async()
        self.draw_ball()
        self.draw_panel()

    def logout(self):
        clear_tokens()
        self.snap = None
        self.status = "未登录"
        self.draw_ball()
        self.draw_panel()

    def refresh_async(self):
        if not load_tokens():
            self.status = "未登录，点「登录 ChatGPT」浏览器授权"
            self.draw_ball()
            self.draw_panel()
            return
        def run():
            try:
                snap = fetch_usage()
                err = None
            except Exception as e:
                snap, err = None, str(e)
            self.root.after(0, lambda: self._refreshed(snap, err))
        threading.Thread(target=run, daemon=True).start()

    def _refreshed(self, snap, err):
        if snap:
            self.snap = snap
            self.status = "更新于 " + time.strftime("%H:%M:%S",
                                                    time.localtime(snap["updated_at"]))
            if snap["limit_reached"]:
                self.status += " · 已达上限"
        elif err:
            self.status = err
        self.draw_ball()
        self.draw_panel()

    def _tick(self):
        if self.panel is not None and self.snap:
            self.draw_panel()
        self.root.after(1000, self._tick)

    def _auto_refresh(self):
        self.refresh_async()
        self.root.after(5 * 60 * 1000, self._auto_refresh)


if __name__ == "__main__":
    App()
