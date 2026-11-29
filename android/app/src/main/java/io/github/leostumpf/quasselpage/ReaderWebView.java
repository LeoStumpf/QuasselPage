package io.github.leostumpf.quasselpage;

import android.content.Context;
import android.view.View;
import android.webkit.WebView;

/**
 * WebView that keeps playing when it is hidden (screen off, app in the background).
 * Chromium suspends media of hidden WebViews; while QuasselPage is reading, the WebView is
 * told it is still visible. The foreground service keeps the process alive meanwhile.
 */
public class ReaderWebView extends WebView {
    private boolean keepAlive;
    private int realVisibility = View.VISIBLE;

    public ReaderWebView(Context context) {
        super(context);
    }

    void setKeepAlive(boolean on) {
        if (keepAlive == on) return;
        keepAlive = on;
        if (!on && realVisibility != View.VISIBLE) super.onWindowVisibilityChanged(realVisibility);
    }

    boolean keepAlive() {
        return keepAlive;
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        realVisibility = visibility;
        super.onWindowVisibilityChanged(keepAlive ? View.VISIBLE : visibility);
    }
}
