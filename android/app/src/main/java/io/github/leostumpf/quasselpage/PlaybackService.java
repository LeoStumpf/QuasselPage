package io.github.leostumpf.quasselpage;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

/**
 * Keeps QuasselPage reading with the screen off: foreground service (type mediaPlayback) with
 * a media notification and MediaSession (headset / lock-screen buttons), plus a partial
 * WakeLock and a WifiLock while audio plays – the audio of every sentence comes from the
 * server. The actual playback stays in the WebView; buttons are sent back to the page.
 *
 * Paused: locks are released, the notification stays (with a Play button) for a while,
 * then the service ends itself.
 */
public class PlaybackService extends Service {
    static final String ACTION_UPDATE = "update";
    static final String ACTION_CMD = "cmd";
    static final String ACTION_STOP = "stop";

    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;
    private static final long IDLE_STOP_MS = 20 * 60 * 1000L;

    /** Receives commands from the notification / media buttons (set by MainActivity). */
    interface Remote {
        void command(String cmd);
    }

    static Remote remote;
    private static PlaybackService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable idleStop = this::stopNow;
    private MediaSession session;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private boolean foreground;
    private boolean playing;
    private String title = "QuasselPage";
    private String text = "";

    /** Called by MainActivity for every state/sentence change reported by the page. */
    static void update(Context ctx, boolean playing, String title, String text) {
        if (instance != null) {
            instance.apply(playing, title, text);
            return;
        }
        if (!playing) return;               // nothing to keep alive
        Intent i = new Intent(ctx, PlaybackService.class).setAction(ACTION_UPDATE)
                .putExtra("playing", true).putExtra("title", title).putExtra("text", text);
        // only reached while the user starts playback in the visible app
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static void stop() {
        if (instance != null) instance.stopNow();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "quasselpage:reading");
        wakeLock.setReferenceCounted(false);
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wm != null) {
            @SuppressWarnings("deprecation")
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "quasselpage:reading");
            wifiLock.setReferenceCounted(false);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, getString(R.string.channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        session = new MediaSession(this, "QuasselPage");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { send("play"); }
            @Override public void onPause() { send("pause"); }
            @Override public void onSkipToNext() { send("next"); }
            @Override public void onSkipToPrevious() { send("prev"); }
            @Override public void onFastForward() { send("fwd"); }
            @Override public void onRewind() { send("back"); }
            @Override public void onStop() { send("pause"); }
        });
        session.setSessionActivity(openApp());
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_UPDATE.equals(action)) {
            apply(intent.getBooleanExtra("playing", false), intent.getStringExtra("title"),
                    intent.getStringExtra("text"));
        } else if (ACTION_CMD.equals(action)) {
            send(intent.getStringExtra("cmd"));         // the page reports back via update()
        } else if (ACTION_STOP.equals(action)) {
            send("pause");
            stopNow();
        } else if (!foreground) {
            stopNow();
        }
        return START_NOT_STICKY;
    }

    private void send(String cmd) {
        if (remote != null && cmd != null) remote.command(cmd);
    }

    void apply(boolean playing, String title, String text) {
        this.playing = playing;
        if (title != null && !title.isEmpty()) this.title = title;
        if (text != null) this.text = text;
        if (playing) {
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
            handler.removeCallbacks(idleStop);
        } else {
            releaseLocks();
            handler.removeCallbacks(idleStop);
            handler.postDelayed(idleStop, IDLE_STOP_MS);
        }
        updateSession();
        if (!foreground) goForeground();
        else ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID, build());
    }

    private void goForeground() {
        Notification n = build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
            foreground = true;
        } catch (RuntimeException e) {
            // Android 12+: not allowed from the background – reading then stops with the screen
            Log.w("QuasselPage", "foreground service refused", e);
        }
    }

    private void updateSession() {
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_STOP;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f)
                .build());
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "QuasselPage")
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, text)
                .build());
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    // The service is already in the foreground while its notification exists, so a plain
    // startService from the notification is allowed.
    private PendingIntent cmd(String action, String cmd, int req) {
        Intent i = new Intent(this, PlaybackService.class).setAction(action).putExtra("cmd", cmd);
        return PendingIntent.getService(this, req, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent cmd(String cmd, int req) {
        return cmd(ACTION_CMD, cmd, req);
    }

    @SuppressWarnings("deprecation")
    private Notification build() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_quassel)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openApp())
                .setDeleteIntent(cmd(ACTION_STOP, "pause", 9))
                .setOngoing(playing)
                .setShowWhen(false)
                .setColor(MainActivity.ACCENT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Zurück", cmd("prev", 1)).build())
                .addAction(playing
                        ? new Notification.Action.Builder(android.R.drawable.ic_media_pause, "Pause", cmd("pause", 2)).build()
                        : new Notification.Action.Builder(android.R.drawable.ic_media_play, "Weiter", cmd("play", 3)).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Vor", cmd("next", 4)).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_LOW);
        return b.build();
    }

    private void releaseLocks() {
        if (wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
    }

    private void stopNow() {
        handler.removeCallbacks(idleStop);
        releaseLocks();
        if (foreground) {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
            foreground = false;
        }
        stopSelf();
        if (instance == this) instance = null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // app swiped away: the WebView is gone, nothing can play any more
        stopNow();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(idleStop);
        releaseLocks();
        session.release();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
