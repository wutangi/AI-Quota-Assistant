package com.zhijie.aiquota;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Read-only ChatGPT usage via the same device-code login + usage endpoint the
 * open-source Codex CLI uses. This is an undocumented/private endpoint: it may
 * change or break without notice. The app never sends chat/Codex requests and
 * never consumes quota; it only reads remaining percentage + reset times.
 */
final class Api {
    private static final String ISSUER = "https://auth.openai.com";
    private static final String BACKEND = "https://chatgpt.com/backend-api";
    private static final String CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann";
    private static final String UA = "ai-quota-float/1.0 (Android)";

    static final class ApiException extends Exception {
        final int code;
        ApiException(int code, String body) {
            super("HTTP " + code + (body == null || body.isEmpty() ? "" : ": " + trim(body)));
            this.code = code;
        }
        private static String trim(String s) {
            return s.length() > 240 ? s.substring(0, 240) : s;
        }
    }

    private Api() {}

    // ---------- device-code login ----------
    static JSONObject requestDeviceCode() throws Exception {
        JSONObject body = new JSONObject();
        body.put("client_id", CLIENT_ID);
        try {
            return postJson(ISSUER + "/api/accounts/deviceauth/usercode", body, null);
        } catch (ApiException e) {
            if (e.code == 404) {
                throw new Exception("这台账号还没开启设备代码登录。请先在 ChatGPT 设置 → 安全里允许设备代码登录，再重试；或用下方手动同步。");
            }
            throw e;
        }
    }

    /** Returns null while the user has not approved yet. */
    static JSONObject pollDeviceToken(String deviceAuthId, String userCode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("device_auth_id", deviceAuthId);
        body.put("user_code", userCode);
        try {
            return postJson(ISSUER + "/api/accounts/deviceauth/token", body, null);
        } catch (ApiException e) {
            if (e.code == 403 || e.code == 404) return null;
            throw e;
        }
    }

    static void exchangeAndSave(Context ctx, String authCode, String codeVerifier) throws Exception {
        exchangeAndSave(ctx, authCode, codeVerifier, ISSUER + "/deviceauth/callback");
    }

    private static void exchangeAndSave(Context ctx, String authCode, String codeVerifier,
                                        String redirectUri) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("client_id", CLIENT_ID);
        form.put("code", authCode);
        form.put("redirect_uri", redirectUri);
        form.put("code_verifier", codeVerifier);
        JSONObject tok = postForm(ISSUER + "/oauth/token", form);
        saveTokenResponse(ctx, tok, null);
    }

    // ---------- browser PKCE login (no device-code toggle needed) ----------
    /** Same loopback flow as Codex CLI's normal browser login: the app listens on
     *  127.0.0.1:1455 (fallback 1457), the phone browser signs in at OpenAI and
     *  redirects back to localhost, which lands in this app. */
    static final class BrowserLogin {
        String url;
        String verifier;
        String state;
        int port;
        ServerSocket server;
        volatile boolean cancelled;

        void cancel() {
            cancelled = true;
            try { if (server != null) server.close(); } catch (Exception ignored) {}
        }
    }

    static BrowserLogin startBrowserLogin() throws Exception {
        BrowserLogin login = new BrowserLogin();
        Exception last = null;
        for (int port : new int[]{1455, 1457}) {
            try {
                login.server = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"));
                login.port = port;
                break;
            } catch (Exception e) { last = e; }
        }
        if (login.server == null) throw new Exception("本地登录端口被占用，请关掉占用 1455 的应用后重试。");
        login.server.setSoTimeout(5000);

        SecureRandom random = new SecureRandom();
        byte[] verifierBytes = new byte[64];
        random.nextBytes(verifierBytes);
        login.verifier = base64Url(verifierBytes);
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(login.verifier.getBytes(StandardCharsets.US_ASCII));
        String challenge = base64Url(digest);
        byte[] stateBytes = new byte[32];
        random.nextBytes(stateBytes);
        login.state = base64Url(stateBytes);

        String redirect = "http://localhost:" + login.port + "/auth/callback";
        login.url = ISSUER + "/oauth/authorize"
                + "?response_type=code"
                + "&client_id=" + enc(CLIENT_ID)
                + "&redirect_uri=" + enc(redirect)
                + "&scope=" + enc("openid profile email offline_access api.connectors.read api.connectors.invoke")
                + "&code_challenge=" + enc(challenge)
                + "&code_challenge_method=S256"
                + "&state=" + enc(login.state)
                + "&id_token_add_organizations=true"
                + "&codex_cli_simplified_flow=true"
                + "&originator=ai_quota_float";
        return login;
    }

    /** Blocks until the browser redirects back, then exchanges the code. */
    static void completeBrowserLogin(Context ctx, BrowserLogin login) throws Exception {
        long deadline = System.currentTimeMillis() + 5 * 60 * 1000L;
        try {
            while (!login.cancelled && System.currentTimeMillis() < deadline) {
                Socket socket;
                try {
                    socket = login.server.accept();
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }
                try {
                    String requestLine = readRequestLine(socket);
                    Map<String, String> query = parseCallbackQuery(requestLine);
                    if (query == null) {
                        respondHtml(socket, "等待登录回调…");
                        continue;
                    }
                    String error = query.get("error");
                    if (error != null && !error.isEmpty()) {
                        respondHtml(socket, "登录未完成，请回到 AI额度助手重试。");
                        throw new Exception("浏览器登录被取消或失败：" + error);
                    }
                    if (!login.state.equals(query.get("state"))) {
                        respondHtml(socket, "登录状态校验失败，请回到 AI额度助手重试。");
                        throw new Exception("登录状态校验失败，请重新登录。");
                    }
                    String code = query.get("code");
                    if (code == null || code.isEmpty()) {
                        respondHtml(socket, "登录回调不完整，请回到 AI额度助手重试。");
                        throw new Exception("登录回调里没有授权码，请重新登录。");
                    }
                    respondHtml(socket, "登录成功！回到 AI额度助手查看额度。");
                    String redirect = "http://localhost:" + login.port + "/auth/callback";
                    exchangeAndSave(ctx, code, login.verifier, redirect);
                    return;
                } finally {
                    try { socket.close(); } catch (Exception ignored) {}
                }
            }
            if (login.cancelled) throw new Exception("已取消登录。");
            throw new Exception("浏览器登录超时（5分钟），请重新登录。");
        } finally {
            login.cancel();
        }
    }

    private static String enc(String v) throws Exception {
        return URLEncoder.encode(v, "UTF-8");
    }

    private static String base64Url(byte[] bytes) {
        return Base64.encodeToString(bytes,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String readRequestLine(Socket socket) throws Exception {
        socket.setSoTimeout(5000);
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String line = reader.readLine();
        return line == null ? "" : line;
    }

    private static Map<String, String> parseCallbackQuery(String requestLine) throws Exception {
        // GET /auth/callback?code=...&state=... HTTP/1.1
        String[] parts = requestLine.split(" ");
        if (parts.length < 2 || !parts[1].startsWith("/auth/callback")) return null;
        Map<String, String> query = new LinkedHashMap<>();
        int q = parts[1].indexOf('?');
        if (q < 0) return query;
        for (String pair : parts[1].substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                query.put(java.net.URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                        java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
            }
        }
        return query;
    }

    private static void respondHtml(Socket socket, String message) {
        try {
            String html = "<!doctype html><html><head><meta charset='utf-8'>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<title>AI额度助手</title></head>"
                    + "<body style='font-family:sans-serif;background:#0b1220;color:#f1f5f9;"
                    + "display:flex;align-items:center;justify-content:center;height:100vh;margin:0'>"
                    + "<div style='text-align:center;padding:24px'><h2>" + message + "</h2></div>"
                    + "</body></html>";
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            OutputStream os = socket.getOutputStream();
            String head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
            os.write(head.getBytes(StandardCharsets.UTF_8));
            os.write(body);
            os.flush();
        } catch (Exception ignored) {}
    }

    private static void saveTokenResponse(Context ctx, JSONObject tok, String fallbackRefresh) throws Exception {
        String access = tok.optString("access_token", "");
        String refresh = tok.optString("refresh_token", "");
        if (refresh.isEmpty() && fallbackRefresh != null) refresh = fallbackRefresh;
        if (access.isEmpty()) throw new Exception("登录返回里没有 access_token，请重新登录。");

        String accountId = Store.accountId(ctx);
        String email = Store.email(ctx);
        String plan = Store.plan(ctx);
        String idToken = tok.optString("id_token", "");
        JSONObject claims = idToken.isEmpty() ? null : jwtPayload(idToken);
        if (claims != null) {
            if (!claims.optString("email", "").isEmpty()) email = claims.optString("email");
            JSONObject auth = claims.optJSONObject("https://api.openai.com/auth");
            if (auth != null) {
                if (!auth.optString("chatgpt_account_id", "").isEmpty())
                    accountId = auth.optString("chatgpt_account_id");
                if (!auth.optString("chatgpt_plan_type", "").isEmpty())
                    plan = auth.optString("chatgpt_plan_type");
            }
        }
        if (accountId == null || accountId.isEmpty()) {
            JSONObject ac = jwtPayload(access);
            if (ac != null) {
                JSONObject auth = ac.optJSONObject("https://api.openai.com/auth");
                if (auth != null) accountId = auth.optString("chatgpt_account_id", "");
            }
        }
        Store.saveTokens(ctx, access, refresh, accountId, email, plan);
    }

    private static void refreshIfNeeded(Context ctx) throws Exception {
        String access = Store.accessToken(ctx);
        if (access == null) throw new Exception("还没登录。");
        long expMs = jwtExpMs(access);
        boolean stale = expMs > 0
                ? expMs - System.currentTimeMillis() < 5 * 60 * 1000L
                : System.currentTimeMillis() - Store.lastRefresh(ctx) > 8L * 24 * 3600 * 1000;
        if (!stale) return;
        String refresh = Store.refreshToken(ctx);
        if (refresh == null || refresh.isEmpty()) throw new Exception("登录已过期，请重新登录。");
        JSONObject body = new JSONObject();
        body.put("grant_type", "refresh_token");
        body.put("client_id", CLIENT_ID);
        body.put("refresh_token", refresh);
        try {
            JSONObject tok = postJson(ISSUER + "/oauth/token", body, null);
            saveTokenResponse(ctx, tok, refresh);
        } catch (ApiException e) {
            if (e.code == 401 || e.code == 400) throw new Exception("登录已过期，请重新登录。");
            throw e;
        }
    }

    // ---------- usage ----------
    static JSONObject fetchUsage(Context ctx) throws Exception {
        refreshIfNeeded(ctx);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + Store.accessToken(ctx));
        String accountId = Store.accountId(ctx);
        if (accountId != null && !accountId.isEmpty()) headers.put("ChatGPT-Account-Id", accountId);
        JSONObject raw;
        try {
            raw = getJson(BACKEND + "/wham/usage", headers);
        } catch (ApiException e) {
            if (e.code == 401 || e.code == 403)
                throw new Exception("额度接口拒绝了这次请求（" + e.code + "）。可能是登录过期或当前网络到不了 chatgpt.com，检查网络/VPN 后重新登录试试。");
            throw e;
        }
        return parseUsage(ctx, raw);
    }

    private static JSONObject parseUsage(Context ctx, JSONObject raw) throws Exception {
        JSONObject snap = new JSONObject();
        String plan = raw.optString("plan_type", Store.plan(ctx));
        snap.put("plan", plan == null ? "" : plan);
        snap.put("email", Store.email(ctx));
        snap.put("source", "auto");
        snap.put("updatedAt", System.currentTimeMillis());

        JSONArray windows = new JSONArray();
        JSONObject rate = raw.optJSONObject("rate_limit");
        boolean limitReached = false;
        if (rate != null) {
            limitReached = rate.optBoolean("limit_reached", false);
            addWindow(windows, rate.optJSONObject("primary_window"));
            addWindow(windows, rate.optJSONObject("secondary_window"));
        }
        // Sort shortest window first (5h before weekly).
        JSONArray sorted = new JSONArray();
        java.util.List<JSONObject> list = new java.util.ArrayList<>();
        for (int i = 0; i < windows.length(); i++) list.add(windows.getJSONObject(i));
        java.util.Collections.sort(list, (a, b) -> Long.compare(
                a.optLong("windowSeconds", Long.MAX_VALUE),
                b.optLong("windowSeconds", Long.MAX_VALUE)));
        for (JSONObject w : list) sorted.put(w);
        snap.put("windows", sorted);
        snap.put("limitReached", limitReached);

        // Per-model / feature limits (e.g. a named model quota), shown as extra
        // rows only; they do not drag the floating-ball percentage.
        JSONArray extra = new JSONArray();
        JSONArray additional = raw.optJSONArray("additional_rate_limits");
        if (additional != null) {
            for (int i = 0; i < additional.length(); i++) {
                JSONObject entry = additional.optJSONObject(i);
                if (entry == null) continue;
                String name = entry.optString("limit_name", "");
                JSONObject rl = entry.optJSONObject("rate_limit");
                if (rl == null) continue;
                addNamedWindow(extra, name, rl.optJSONObject("primary_window"));
                addNamedWindow(extra, name, rl.optJSONObject("secondary_window"));
            }
        }
        JSONObject codeReview = raw.optJSONObject("code_review_rate_limit");
        if (codeReview != null) {
            addNamedWindow(extra, "Code Review", codeReview.optJSONObject("primary_window"));
            addNamedWindow(extra, "Code Review", codeReview.optJSONObject("secondary_window"));
        }
        snap.put("extraWindows", extra);

        JSONObject credits = raw.optJSONObject("credits");
        if (credits != null && credits.has("balance") && !credits.isNull("balance")) {
            snap.put("credits", credits.optString("balance", ""));
        }
        JSONObject resets = raw.optJSONObject("rate_limit_reset_credits");
        if (resets != null) snap.put("resetCredits", resets.optInt("available_count", 0));
        return snap;
    }

    private static void addWindow(JSONArray out, JSONObject w) throws Exception {
        if (w == null) return;
        long seconds = w.optLong("limit_window_seconds", 0);
        double used = w.optDouble("used_percent", -1);
        if (used < 0) return;
        int left = (int) Math.round(100 - used);
        left = Math.max(0, Math.min(100, left));
        long resetAtMs = 0;
        long resetAt = w.optLong("reset_at", 0);
        if (resetAt > 0) resetAtMs = resetAt * 1000L;
        else {
            long after = w.optLong("reset_after_seconds", 0);
            if (after > 0) resetAtMs = System.currentTimeMillis() + after * 1000L;
        }
        JSONObject o = new JSONObject();
        o.put("label", labelFor(seconds));
        o.put("left", left);
        o.put("resetAt", resetAtMs);
        o.put("windowSeconds", seconds);
        out.put(o);
    }

    private static void addNamedWindow(JSONArray out, String name, JSONObject w) throws Exception {
        if (w == null || name == null || name.isEmpty()) return;
        int before = out.length();
        addWindow(out, w);
        if (out.length() > before) {
            JSONObject o = out.getJSONObject(out.length() - 1);
            o.put("label", name + " · " + o.optString("label", "额度"));
        }
    }

    static String labelFor(long seconds) {
        if (seconds == 18000) return "5小时额度";
        if (seconds == 604800) return "每周额度";
        if (seconds == 86400) return "每日额度";
        if (seconds > 0 && seconds % 86400 == 0) return (seconds / 86400) + "天额度";
        if (seconds > 0 && seconds % 3600 == 0) return (seconds / 3600) + "小时额度";
        return "额度";
    }

    // ---------- http ----------
    private static JSONObject postJson(String url, JSONObject body, Map<String, String> headers) throws Exception {
        return request("POST", url, body.toString(), "application/json", headers);
    }

    private static JSONObject postForm(String url, Map<String, String> form) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), "UTF-8"))
              .append('=')
              .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        return request("POST", url, sb.toString(), "application/x-www-form-urlencoded", null);
    }

    private static JSONObject getJson(String url, Map<String, String> headers) throws Exception {
        return request("GET", url, null, null, headers);
    }

    private static JSONObject request(String method, String url, String payload,
                                      String contentType, Map<String, String> headers) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "application/json");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet())
                conn.setRequestProperty(e.getKey(), e.getValue());
        }
        if (payload != null) {
            conn.setDoOutput(true);
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType);
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        String text = readAll(in);
        conn.disconnect();
        if (code < 200 || code >= 300) throw new ApiException(code, text);
        if (text == null || text.trim().isEmpty()) return new JSONObject();
        return new JSONObject(text);
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    // ---------- jwt ----------
    static JSONObject jwtPayload(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length < 2) return null;
            byte[] decoded = Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            return new JSONObject(new String(decoded, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private static long jwtExpMs(String jwt) {
        JSONObject p = jwtPayload(jwt);
        if (p == null) return 0;
        long exp = p.optLong("exp", 0);
        return exp > 0 ? exp * 1000L : 0;
    }
}
