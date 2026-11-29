package io.github.leostumpf.quasselpage;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * QuasselPage for Android: a WebView on the own QuasselPage server (home network / VPN only).
 * The whole interface comes from the server; the app logs in by itself, shows a local page
 * when the server is unreachable, keeps reading with the screen off (PlaybackService) and
 * offers updates the server publishes (GET /api/app).
 */
public class MainActivity extends Activity implements PlaybackService.Remote {
    private static final String TAG = "QuasselPage";
    private static final String START = "file:///android_asset/start.html";
    private static final int REQ_FILE = 1;
    private static final int REQ_NOTIFY = 2;
    static final int ACCENT = 0xFF0E6B55;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private ReaderWebView web;
    private Zugang zugang;
    private volatile String lastError = "";
    private volatile boolean localPage = true;
    private int connectGen;
    private long lastAutoLogin;
    private boolean updateChecked;
    private boolean clearHistory;
    private boolean startReady;
    private String localMode = "loading";
    private boolean installWanted;
    private JSONObject pendingUpdate;
    private ValueCallback<Uri[]> fileCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(ACCENT);
        web = new ReaderWebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        // the page fills the area between the system bars, the green root shows behind them
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        applyInsets(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        // sentence after sentence is a new <audio> play() without a tap
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " QuasselPageApp/" + BuildConfig.VERSION_NAME);
        CookieManager.getInstance().setAcceptCookie(true);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        web.addJavascriptInterface(new Bridge(), "QuasselAndroid");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());

        PlaybackService.remote = this;
        connect(false, "/");
    }

    // ---- window insets (Android 15 draws edge to edge) -----------------------------------

    @SuppressWarnings("deprecation")
    private void applyInsets(View root) {
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                        | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            }
            return in;
        });
    }

    // ---- connecting ---------------------------------------------------------------------

    private void showLocal(String mode) {
        localPage = true;
        web.setKeepAlive(false);
        localMode = mode;
        String cur = web.getUrl();
        if (startReady && cur != null && cur.startsWith(START)) applyLocalMode();
        else if (cur == null || !cur.startsWith(START)) web.loadUrl(START + "#" + mode);
        // else: start page still loading, onPageFinished applies the mode
    }

    private void applyLocalMode() {
        web.evaluateJavascript("if (location.hash !== '#" + localMode + "') location.hash = '" + localMode
                + "'; else render();", null);
    }

    /**
     * Checks the server (must resolve to a private address), logs in if needed and loads it.
     * silent: automatic retry from the offline page – stay there quietly on failure.
     */
    private void connect(boolean silent, String path) {
        connect(silent, path, false);
    }

    /** login: always log in (new password typed in) instead of trusting an existing session. */
    private void connect(boolean silent, String path, boolean login) {
        zugang = Zugang.load(this);
        final int gen = ++connectGen;
        if (!zugang.complete()) {
            lastError = "";
            showLocal("setup");
            return;
        }
        if (!silent) showLocal("loading");
        final Zugang z = zugang;
        io.execute(() -> {
            String mode = null;
            String error = "";
            try {
                if (!Zugang.isPrivate(z.url)) {
                    mode = "setup";
                    error = "Das ist keine Adresse im Heimnetz oder VPN – QuasselPage verbindet sich nur dorthin.";
                } else {
                    Zugang.Reply r = z.get("/api/status", 4000);
                    if (r.code == 401 || (login && r.code == 200)) {
                        lastAutoLogin = System.currentTimeMillis();
                        int code = z.login();
                        if (code == 401) {
                            mode = "setup";
                            error = z.builtIn ? "Das eingebaute Passwort passt nicht mehr. Bitte hier eingeben."
                                    : "Falsches Passwort.";
                        } else if (code != 303 && code != 302 && code != 200) {
                            mode = "offline";
                            error = "Anmeldung fehlgeschlagen (HTTP " + code + ").";
                        }
                    } else if (r.code != 200) {
                        mode = "offline";
                        error = "Der Server antwortet mit HTTP " + r.code + ".";
                    }
                }
            } catch (IOException e) {
                mode = "offline";
                error = "";
                Log.i(TAG, "server unreachable: " + e);
            }
            final String m = mode;
            final String err = error;
            ui.post(() -> {
                if (gen != connectGen || isFinishing()) return;
                if (m == null) {
                    localPage = false;
                    clearHistory = true;          // "back" must not lead to the start page
                    web.loadUrl(z.url + path);
                } else if (!silent || !"offline".equals(m)) {
                    lastError = err;
                    showLocal(m);
                }
            });
        });
    }

    private final class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            return leave(req.getUrl().toString());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return leave(url);
        }

        /** Only the own server stays in the app; everything else opens in the browser. */
        private boolean leave(String url) {
            if (url.startsWith(START) || zugang.isServer(url)) return false;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (ActivityNotFoundException ignored) {
                // nothing that can open it
            }
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            localPage = url.startsWith(START);
            startReady = false;
            if (!isReader(url)) {
                web.setKeepAlive(false);
                PlaybackService.stop();
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (url.startsWith(START)) {
                startReady = true;
                if (localPage) applyLocalMode();
                return;
            }
            if (localPage) return;
            Uri u = Uri.parse(url);
            if ("/login".equals(u.getPath())) {
                // session gone (password changed, cookies cleared): log in again by itself, once
                if (System.currentTimeMillis() - lastAutoLogin > 30_000) {
                    String next = u.getQueryParameter("next");
                    connect(false, next != null && next.startsWith("/") && !next.startsWith("//") ? next : "/");
                }
                return;
            }
            CookieManager.getInstance().flush();
            if (clearHistory) {
                clearHistory = false;
                web.clearHistory();
            }
            if (!updateChecked) {
                updateChecked = true;
                checkUpdate();
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError error) {
            if (Build.VERSION.SDK_INT >= 23 && req.isForMainFrame()) failed(error.getDescription().toString());
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onReceivedError(WebView view, int code, String description, String url) {
            if (Build.VERSION.SDK_INT < 23) failed(description);
        }

        private void failed(String what) {
            Log.i(TAG, "page failed: " + what);
            lastError = "";
            showLocal("offline");
        }
    }

    private static boolean isReader(String url) {
        String p = Uri.parse(url).getPath();
        return p != null && p.startsWith("/reader/");
    }

    // ---- PDF import: <input type="file"> ------------------------------------------------

    private final class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            Intent i = params.createIntent();
            if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(i, REQ_FILE);
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                return false;
            }
            return true;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    result = new Uri[data.getClipData().getItemCount()];
                    for (int k = 0; k < result.length; k++) result[k] = data.getClipData().getItemAt(k).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    // ---- page <-> app --------------------------------------------------------------------

    /** Exposed to the pages as window.QuasselAndroid. */
    private final class Bridge {
        /** Reader page: playing or not, document title, current sentence. */
        @JavascriptInterface
        public void playback(boolean playing, String title, String text) {
            ui.post(() -> {
                if (localPage) return;
                web.setKeepAlive(playing);
                if (playing) askNotifications();
                PlaybackService.update(MainActivity.this, playing, title, text);
            });
        }

        // the rest only for the local start page
        @JavascriptInterface
        public String info() {
            JSONObject o = new JSONObject();
            try {
                Zugang z = zugang;
                o.put("server", z == null ? "" : z.url);
                o.put("builtIn", z != null && z.builtIn);
                o.put("hasBuiltIn", Zugang.hasBuiltIn());
                o.put("error", lastError);
                o.put("version", BuildConfig.VERSION_NAME);
            } catch (JSONException ignored) {
                // cannot happen
            }
            return o.toString();
        }

        @JavascriptInterface
        public void retry(boolean silent) {
            ui.post(() -> { if (localPage) connect(silent, "/"); });
        }

        @JavascriptInterface
        public void openSetup() {
            ui.post(() -> { if (localPage) { lastError = ""; showLocal("setup"); } });
        }

        @JavascriptInterface
        public void saveServer(String url, String password) {
            ui.post(() -> {
                if (!localPage) return;
                String u = Zugang.normalise(url);
                if (u.isEmpty()) {
                    lastError = "Bitte eine Adresse wie http://192.168.2.46:8743 eingeben.";
                    showLocal("setup");
                    return;
                }
                if (Zugang.hasBuiltIn() && u.startsWith("http://") && !sameHost(u, BuildConfig.SERVER_URL)) {
                    // this build allows cleartext HTTP only for its built-in server (network_security_config)
                    lastError = "Diese App-Variante kann per http:// nur den eingebauten Server ("
                            + Uri.parse(BuildConfig.SERVER_URL).getHost() + ") erreichen.";
                    showLocal("setup");
                    return;
                }
                Zugang.save(MainActivity.this, u, password == null ? "" : password);
                connect(false, "/", true);
            });
        }

        @JavascriptInterface
        public void resetServer() {
            ui.post(() -> {
                if (!localPage) return;
                Zugang.reset(MainActivity.this);
                connect(false, "/", true);
            });
        }
    }

    static boolean sameHost(String a, String b) {
        String ha = Uri.parse(a).getHost(), hb = Uri.parse(b).getHost();
        return ha != null && ha.equalsIgnoreCase(hb);
    }

    /** Notification / headset buttons → the reader page (window.quasselRemote). */
    @Override
    public void command(String cmd) {
        ui.post(() -> {
            if (web == null || localPage) return;
            if ("play".equals(cmd) || "toggle".equals(cmd)) {
                web.setKeepAlive(true);       // hidden WebViews do not start media
                web.onResume();
            }
            web.evaluateJavascript("window.quasselRemote && window.quasselRemote(" + JSONObject.quote(cmd) + ")", null);
        });
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        if (p.getBoolean("askedNotify", false)) return;
        p.edit().putBoolean("askedNotify", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
    }

    // ---- self-update from the own server ------------------------------------------------

    private void checkUpdate() {
        final Zugang z = zugang;
        io.execute(() -> {
            try {
                Zugang.Reply r = z.get("/api/app", 5000);
                if (r.code != 200) return;
                JSONObject v = new JSONObject(r.text());
                if (v.getInt("versionCode") <= BuildConfig.VERSION_CODE) return;
                ui.post(() -> offerUpdate(v, false));
            } catch (IOException | JSONException e) {
                Log.i(TAG, "update check: " + e);
            }
        });
    }

    private void offerUpdate(JSONObject v, boolean force) {
        if (isFinishing()) return;
        String name = v.optString("versionName");
        SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        if (!force && name.equals(p.getString("skipUpdate", ""))) return;
        new AlertDialog.Builder(this)
                .setTitle("Neue Version verfügbar")
                .setMessage("QuasselPage " + name + " liegt auf deinem Server (installiert: "
                        + BuildConfig.VERSION_NAME + ").")
                .setPositiveButton("Installieren", (d, w) -> install(v))
                .setNegativeButton("Später", (d, w) -> p.edit().putString("skipUpdate", name).apply())
                .show();
    }

    private void install(JSONObject v) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls() && !installWanted) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
                pendingUpdate = v;
                installWanted = true;
                Toast.makeText(this, "Bitte „Apps aus dieser Quelle zulassen“ einschalten und zurückkehren.",
                        Toast.LENGTH_LONG).show();
                return;
            } catch (ActivityNotFoundException e) {
                // no such settings screen: the installer itself asks for the permission
            }
        }
        installWanted = false;
        Toast.makeText(this, "Lade das Update …", Toast.LENGTH_SHORT).show();
        final Zugang z = zugang;
        io.execute(() -> {
            try {
                File f = Build.VERSION.SDK_INT >= 24 ? ApkProvider.file(this)
                        : new File(getExternalFilesDir(null), ApkProvider.NAME);
                HttpURLConnection c = z.open("/api/app/quasselpage.apk", 8000);
                try {
                    if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                    try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(f)) {
                        byte[] buf = new byte[65536];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    }
                } finally {
                    c.disconnect();
                }
                ui.post(() -> openInstaller(f));
            } catch (IOException e) {
                Log.w(TAG, "update download", e);
                ui.post(() -> Toast.makeText(this, "Update konnte nicht geladen werden: " + e.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void openInstaller(File f) {
        Intent i;
        if (Build.VERSION.SDK_INT >= 24) {
            i = new Intent(Intent.ACTION_INSTALL_PACKAGE).setData(ApkProvider.uri(this))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            i = new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), ApkProvider.MIME);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Kein Paket-Installer gefunden.", Toast.LENGTH_LONG).show();
        }
    }

    // ---- lifecycle ------------------------------------------------------------------------

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        if (installWanted && pendingUpdate != null) {
            installWanted = false;
            if (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()) install(pendingUpdate);
        }
    }

    @Override
    protected void onPause() {
        // Never pause the reader page: it may be reading (or be asked to via the notification).
        String url = web.getUrl();
        if (url == null || !isReader(url)) web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    /** Media keys while the app has focus: the WebView would swallow them. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        String cmd = null;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK: cmd = "toggle"; break;
            case KeyEvent.KEYCODE_MEDIA_PLAY: cmd = "play"; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: cmd = "pause"; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: cmd = "next"; break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: cmd = "prev"; break;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: cmd = "fwd"; break;
            case KeyEvent.KEYCODE_MEDIA_REWIND: cmd = "back"; break;
            default: break;
        }
        if (cmd == null || localPage) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_UP && e.getRepeatCount() == 0) command(cmd);
        return true;
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (!localPage && web.canGoBack()) {
            web.goBack();
        } else if (web.keepAlive()) {
            moveTaskToBack(true);       // keep reading in the background
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (PlaybackService.remote == this) PlaybackService.remote = null;
        PlaybackService.stop();
        io.shutdownNow();
        web.destroy();
        super.onDestroy();
    }
}
