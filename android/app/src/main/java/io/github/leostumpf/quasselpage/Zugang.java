package io.github.leostumpf.quasselpage;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.webkit.CookieManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Server access ("Zugang"): address + password, either built in (BuildConfig, from
 * .env.android.local) or typed in on first start (private SharedPreferences, wins over the
 * built-in values). Also the small HTTP helpers that run before the WebView loads anything.
 */
final class Zugang {
    private static final String PREFS = "zugang";

    final String url;       // e.g. http://192.168.2.46:8743, no trailing slash
    final String password;
    final boolean builtIn;

    private Zugang(String url, String password, boolean builtIn) {
        this.url = url;
        this.password = password;
        this.builtIn = builtIn;
    }

    static Zugang load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String url = p.getString("url", null);
        if (url != null && !url.isEmpty()) return new Zugang(url, p.getString("password", ""), false);
        return new Zugang(BuildConfig.SERVER_URL, BuildConfig.SERVER_PASSWORD, true);
    }

    static boolean hasBuiltIn() {
        return !BuildConfig.SERVER_URL.isEmpty();
    }

    static void save(Context ctx, String url, String password) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("url", url).putString("password", password).apply();
    }

    /** Back to the built-in access (if any). */
    static void reset(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
    }

    boolean complete() {
        return url != null && !url.isEmpty() && password != null;
    }

    /** Normalises user input like "192.168.2.46:8743" to "http://192.168.2.46:8743". */
    static String normalise(String input) {
        String s = input == null ? "" : input.trim();
        if (s.isEmpty()) return "";
        if (!s.contains("://")) s = "http://" + s;
        Uri u = Uri.parse(s);
        if (u.getHost() == null || u.getHost().isEmpty()) return "";
        String scheme = u.getScheme() == null ? "http" : u.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) return "";
        int port = u.getPort();
        String host = u.getHost().contains(":") ? "[" + u.getHost() + "]" : u.getHost();
        return scheme + "://" + host + (port > 0 ? ":" + port : "");
    }

    /** Same scheme, host and port as the server? */
    boolean isServer(String other) {
        if (other == null || url == null || url.isEmpty()) return false;
        Uri a = Uri.parse(url), b = Uri.parse(other);
        return eq(a.getScheme(), b.getScheme()) && eq(a.getHost(), b.getHost()) && port(a) == port(b);
    }

    private static int port(Uri u) {
        if (u.getPort() > 0) return u.getPort();
        return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }

    private static boolean eq(String a, String b) {
        return a != null && a.equalsIgnoreCase(b);
    }

    /**
     * Home network or VPN only: every address the host resolves to must be private
     * (RFC 1918, CGNAT/Tailscale 100.64/10, link-local, loopback, IPv6 ULA). Network call.
     */
    static boolean isPrivate(String url) throws IOException {
        String host = Uri.parse(url).getHost();
        if (host == null) return false;
        InetAddress[] all = InetAddress.getAllByName(host);
        if (all.length == 0) return false;
        for (InetAddress a : all) {
            if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()) continue;
            byte[] b = a.getAddress();
            if (a instanceof Inet4Address && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64) continue;
            if (a instanceof Inet6Address && (b[0] & 0xfe) == 0xfc) continue;
            return false;
        }
        return true;
    }

    // ---- HTTP -----------------------------------------------------------------

    static final class Reply {
        final int code;
        final byte[] body;
        final Map<String, List<String>> headers;

        Reply(int code, byte[] body, Map<String, List<String>> headers) {
            this.code = code;
            this.body = body;
            this.headers = headers;
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    HttpURLConnection open(String path, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url + path).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs * 3);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        String cookie = CookieManager.getInstance().getCookie(url);
        if (cookie != null) c.setRequestProperty("Cookie", cookie);
        return c;
    }

    Reply get(String path, int timeoutMs) throws IOException {
        HttpURLConnection c = open(path, timeoutMs);
        try {
            return read(c);
        } finally {
            c.disconnect();
        }
    }

    /**
     * Logs in like the server's login form and hands the session cookie to the WebView.
     * Returns the HTTP code: 303 = logged in, 401 = wrong password.
     */
    int login() throws IOException {
        HttpURLConnection c = open("/login", 5000);
        try {
            byte[] form = ("password=" + URLEncoder.encode(password, "UTF-8") + "&next=%2F")
                    .getBytes(StandardCharsets.UTF_8);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            c.setFixedLengthStreamingMode(form.length);
            try (OutputStream o = c.getOutputStream()) {
                o.write(form);
            }
            Reply r = read(c);
            if (r.code == 303 || r.code == 302 || r.code == 200) {
                CookieManager cm = CookieManager.getInstance();
                for (Map.Entry<String, List<String>> h : r.headers.entrySet()) {
                    if (h.getKey() == null || !h.getKey().equalsIgnoreCase("Set-Cookie")) continue;
                    for (String v : h.getValue()) cm.setCookie(url, v);
                }
                cm.flush();
            }
            return r.code;
        } finally {
            c.disconnect();
        }
    }

    private static Reply read(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            try (InputStream i = in) {
                byte[] buf = new byte[8192];
                for (int n; (n = i.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > 1 << 20) break;   // small JSON replies only
                }
            }
        }
        return new Reply(code, out.toByteArray(), c.getHeaderFields());
    }
}
