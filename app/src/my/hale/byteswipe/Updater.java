package my.hale.byteswipe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;

/** In-app updates: reads version.json from GitHub, downloads the APK, hands it to Android's installer. */
final class Updater {
    static final String VERSION_URL = "https://raw.githubusercontent.com/halezaee/byteswipe/main/version.json";
    static final String ACTION = "my.hale.byteswipe.INSTALL_STATUS";

    interface Found { void onResult(Info info, String error); }
    interface Progress { void onProgress(int pct); void onFailed(String msg); }

    static final class Info { int code; String name, apk, notes; }

    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean registered;
    Progress current;

    Updater(Activity a) { act = a; }

    int myCode() {
        try { return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionCode; } catch (Exception e) { return 0; }
    }

    String myName() {
        try { return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    /** Calls back with info when a newer version exists, null when up to date. */
    void check(Found cb) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(VERSION_URL + "?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000); c.setUseCaches(false);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) { byte[] b = new byte[8192]; int n; while ((n = in.read(b)) > 0) bo.write(b, 0, n); }
                JSONObject j = new JSONObject(bo.toString("UTF-8"));
                Info i = new Info();
                i.code = j.getInt("versionCode"); i.name = j.optString("versionName"); i.apk = j.getString("apk"); i.notes = j.optString("notes");
                final Info out = i.code > myCode() ? i : null;
                ui.post(() -> cb.onResult(out, null));
            } catch (Throwable t) {
                ui.post(() -> cb.onResult(null, "Couldn't check for updates. Check your internet."));
            }
        });
    }

    /** Download the APK straight into a PackageInstaller session, then ask Android to install it. */
    void install(Info info, Progress p) {
        current = p;
        registerOnce();
        Executors.newSingleThreadExecutor().execute(() -> {
            PackageInstaller pi = act.getPackageManager().getPackageInstaller();
            PackageInstaller.Session s = null;
            try {
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(act.getPackageName());
                if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                int id = pi.createSession(sp);
                s = pi.openSession(id);
                HttpURLConnection c = open(info.apk);
                long total = c.getContentLengthLong();
                try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("base.apk", 0, total > 0 ? total : -1)) {
                    byte[] b = new byte[65536]; int n; long done = 0; int last = -1;
                    while ((n = in.read(b)) > 0) {
                        out.write(b, 0, n); done += n;
                        int pct = total > 0 ? (int) (done * 100 / total) : -1;
                        if (pct != last) { last = pct; final int fp = pct; ui.post(() -> { if (current != null) current.onProgress(fp); }); }
                    }
                    s.fsync(out);
                }
                Intent it = new Intent(ACTION).setPackage(act.getPackageName());
                int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                PendingIntent pend = PendingIntent.getBroadcast(act, id, it, fl);
                s.commit(pend.getIntentSender());
                s.close();
            } catch (Throwable t) {
                if (s != null) try { s.abandon(); } catch (Throwable ignored) {}
                final String m = t.getMessage();
                ui.post(() -> { if (current != null) current.onFailed("Update failed" + (m != null ? ": " + m : "")); });
            }
        });
    }

    /** Follows GitHub's redirects (releases/latest/download -> CDN). */
    private static HttpURLConnection open(String url) throws Exception {
        for (int i = 0; i < 6; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false); c.setConnectTimeout(10000); c.setReadTimeout(20000);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) { url = c.getHeaderField("Location"); c.disconnect(); continue; }
            if (code != 200) throw new Exception("HTTP " + code);
            return c;
        }
        throw new Exception("too many redirects");
    }

    private void registerOnce() {
        if (registered) return;
        registered = true;
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); act.startActivity(confirm); }
                } else if (st != PackageInstaller.STATUS_SUCCESS) {
                    String m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    if (current != null) current.onFailed(st == PackageInstaller.STATUS_FAILURE_ABORTED ? "Update cancelled" : "Update failed" + (m != null ? ": " + m : ""));
                }
            }
        };
        IntentFilter f = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else act.registerReceiver(r, f);
    }
}
