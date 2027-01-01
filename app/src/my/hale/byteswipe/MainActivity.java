package my.hale.byteswipe;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentUris;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

/** ByteSwipe: swipe right to keep, left to add to the delete list, then delete all at once. */
public class MainActivity extends Activity {

    // ---- palette (dark, Fluent acrylic + Material shapes) ----
    // bento: black canvas, black (#161616) and white cards, red-orange accent
    static final int BG = 0xFF000000, SURF = 0xFF161616, STROKE = 0, TXT = 0xFFFFFFFF, SUB = 0xFF8A8A8A,
            DIM = 0xFF666666, ACC1 = 0xFFE8472F, ACC2 = 0xFFE8472F, ACC = 0xFFE8472F, KEEP = 0xFF2FD37F, DEL = 0xFFE8472F, DEL2 = 0xFFE8472F,
            INK = 0xFF111111, WHITE = 0xFFFFFFFF, PILL = 0xFF262626, LINE = 0xFF262626;

    static final int REQ_PERM = 1, REQ_DELETE = 2;
    static final int SORT_NEW = 0, SORT_OLD = 1, SORT_BIG = 2;
    static final int TYPE_ALL = 0, TYPE_PHOTO = 1, TYPE_VIDEO = 2;

    final Handler ui = new Handler(Looper.getMainLooper());
    Typeface fR, fS, fB, fX;
    Loader loader;
    Updater updater;
    Updater.Info update; boolean updateChecked;
    LinearLayout updateBox;
    SharedPreferences prefs;
    FrameLayout root;

    // data
    final List<Media> all = new ArrayList<>();
    final Map<String, Media> byKey = new HashMap<>();
    final Set<String> kept = new HashSet<>();
    final Set<String> toDelete = new HashSet<>();   // order kept by list below
    final List<String> deleteOrder = new ArrayList<>();
    boolean loaded = false;

    // filters
    int type = TYPE_ALL, sort = SORT_NEW;
    final Set<String> offBuckets = new HashSet<>();

    // swipe session
    final List<Media> pile = new ArrayList<>();
    int idx = 0;
    final ArrayList<String[]> history = new ArrayList<>(); // {key, "k"|"d"}
    boolean muted = true;
    String screen = "";
    int screenW, cardPx;

    // ---------------------------------------------------------------- lifecycle
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setStatusBarColor(BG); w.setNavigationBarColor(BG);
        fR = font("Inter-Regular"); fS = font("Inter-SemiBold"); fB = font("Inter-Bold"); fX = font("Inter-ExtraBold");
        loader = new Loader(this);
        updater = new Updater(this);
        prefs = getSharedPreferences("bs", MODE_PRIVATE);
        kept.addAll(prefs.getStringSet("kept", new HashSet<>()));
        String d = prefs.getString("del", "");
        for (String k : d.split(",")) if (!k.isEmpty() && toDelete.add(k)) deleteOrder.add(k);
        muted = prefs.getBoolean("muted", true);
        screenW = getResources().getDisplayMetrics().widthPixels;
        cardPx = Math.min(1440, Math.max(720, screenW));
        root = new FrameLayout(this);
        root.setBackground(glow());
        setContentView(root);
        if (hasPerm()) loadMedia(); else showWelcome();
    }

    Typeface font(String n) {
        try { return Typeface.createFromAsset(getAssets(), "fonts/" + n + ".otf"); } catch (Throwable t) { return Typeface.DEFAULT; }
    }

    @Override protected void onPause() { super.onPause(); stopVideo(); save(); }
    @Override protected void onResume() { super.onResume(); if ("swipe".equals(screen) && top != null) startVideoIfNeeded(); }

    @Override public void onBackPressed() {
        switch (screen) {
            case "swipe": showChoose(); break;
            case "review": if (idx < pile.size()) showSwipe(false); else showChoose(); break;
            case "done": showChoose(); break;
            default: super.onBackPressed();
        }
    }

    void save() {
        prefs.edit().putStringSet("kept", new HashSet<>(kept)).putString("del", TextUtils.join(",", deleteOrder))
                .putBoolean("muted", muted).apply();
    }

    // ---------------------------------------------------------------- permissions
    String[] perms() {
        if (Build.VERSION.SDK_INT >= 34) return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"};
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO};
        if (Build.VERSION.SDK_INT >= 30) return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE};
    }

    boolean hasPerm() {
        if (Build.VERSION.SDK_INT >= 33) {
            boolean full = granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO);
            boolean part = Build.VERSION.SDK_INT >= 34 && granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED");
            return full || part;
        }
        boolean r = granted(Manifest.permission.READ_EXTERNAL_STORAGE);
        if (Build.VERSION.SDK_INT < 30) r = r && granted(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        return r;
    }

    boolean granted(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] g) {
        if (rc != REQ_PERM) return;
        if (hasPerm()) loadMedia();
        else showWelcome(true);
    }

    // ---------------------------------------------------------------- loading
    void loadMedia() {
        showLoading();
        Executors.newSingleThreadExecutor().execute(() -> {
            List<Media> list = new ArrayList<>();
            query(list, false);
            query(list, true);
            ui.post(() -> {
                all.clear(); byKey.clear();
                all.addAll(list);
                for (Media m : all) byKey.put(m.key(), m);
                // drop saved keys whose files are gone
                deleteOrder.retainAll(byKey.keySet());
                toDelete.retainAll(byKey.keySet());
                loaded = true;
                showChoose();
            });
        });
    }

    void query(List<Media> out, boolean video) {
        Uri base = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        List<String> cols = new ArrayList<>();
        Collections.addAll(cols, "_id", "_display_name", "_size", "datetaken", "date_added", "width", "height", "bucket_display_name");
        if (video) cols.add("duration");
        try (Cursor c = getContentResolver().query(base, cols.toArray(new String[0]), null, null, null)) {
            if (c == null) return;
            int iId = c.getColumnIndex("_id"), iN = c.getColumnIndex("_display_name"), iS = c.getColumnIndex("_size"),
                    iT = c.getColumnIndex("datetaken"), iA = c.getColumnIndex("date_added"), iW = c.getColumnIndex("width"),
                    iH = c.getColumnIndex("height"), iB = c.getColumnIndex("bucket_display_name"), iD = c.getColumnIndex("duration");
            while (c.moveToNext()) {
                long id = c.getLong(iId);
                long t = iT >= 0 ? c.getLong(iT) : 0;
                if (t <= 0 && iA >= 0) t = c.getLong(iA) * 1000L;
                out.add(new Media(id, video, ContentUris.withAppendedId(base, id), iN >= 0 ? c.getString(iN) : "",
                        iS >= 0 ? c.getLong(iS) : 0, t, iW >= 0 ? c.getInt(iW) : 0, iH >= 0 ? c.getInt(iH) : 0,
                        iD >= 0 ? c.getLong(iD) : 0, iB >= 0 ? c.getString(iB) : null));
            }
        } catch (Throwable ignored) {}
    }

    /** Items not yet decided, matching the current filters, sorted. */
    List<Media> filtered(boolean ignoreBuckets) {
        List<Media> r = new ArrayList<>();
        for (Media m : all) {
            if (kept.contains(m.key()) || toDelete.contains(m.key())) continue;
            if (type == TYPE_PHOTO && m.video) continue;
            if (type == TYPE_VIDEO && !m.video) continue;
            if (!ignoreBuckets && offBuckets.contains(m.bucket)) continue;
            r.add(m);
        }
        if (sort == SORT_NEW) Collections.sort(r, (a, b) -> Long.compare(b.date, a.date));
        else if (sort == SORT_OLD) Collections.sort(r, (a, b) -> Long.compare(a.date, b.date));
        else Collections.sort(r, (a, b) -> Long.compare(b.size, a.size));
        return r;
    }

    // ---------------------------------------------------------------- screens
    void setScreen(String name, View v) {
        stopVideo();
        screen = name;
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        v.setAlpha(0f); v.setTranslationY(dp(12));
        v.animate().alpha(1f).translationY(0).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
    }

    void showLoading() {
        LinearLayout l = col(); l.setGravity(Gravity.CENTER);
        l.addView(logo(dp(84)));
        TextView t = text("Reading your gallery…", 16, SUB, fS); t.setPadding(0, dp(22), 0, 0);
        l.addView(t);
        setScreen("loading", l);
    }

    void showWelcome() { showWelcome(false); }

    void showWelcome(boolean denied) {
        LinearLayout l = col(); l.setPadding(dp(24), dp(40), dp(24), dp(28));
        LinearLayout mid = col(); mid.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        FrameLayout art = new FrameLayout(this);
        View c1 = new View(this); c1.setBackground(round(0xCC1FA2A8, 0xCC0C4A6E, dp(22))); c1.setRotation(-14);
        View c2 = new View(this); c2.setBackground(round(0xCCC0475A, 0xCCF7B267, dp(22))); c2.setRotation(14);
        c1.setTranslationX(-dp(46)); art.addView(c1, new FrameLayout.LayoutParams(dp(120), dp(160), Gravity.CENTER));
        c2.setTranslationX(dp(46)); art.addView(c2, new FrameLayout.LayoutParams(dp(120), dp(160), Gravity.CENTER));
        art.addView(logo(dp(100)), new FrameLayout.LayoutParams(dp(100), dp(130), Gravity.CENTER));
        mid.addView(art, new LinearLayout.LayoutParams(dp(240), dp(200)));
        TextView h = text("ByteSwipe", 40, TXT, fX); h.setPadding(0, dp(30), 0, 0); h.setLetterSpacing(-0.02f);
        mid.addView(h);
        TextView s = text("Swipe through every photo and video. Keep what matters, clear the rest in one tap.", 17, 0xFF9AA3B5, fR);
        s.setGravity(Gravity.CENTER); s.setLineSpacing(0, 1.25f); s.setPadding(dp(16), dp(12), dp(16), 0);
        mid.addView(s);
        LinearLayout chips = row(); chips.setPadding(0, dp(26), 0, 0); chips.setGravity(Gravity.CENTER);
        chips.addView(chip("→  Keep", false, KEEP)); chips.addView(space(dp(10)));
        chips.addView(chip("←  Delete", false, DEL2));
        mid.addView(chips);
        l.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1));
        if (denied) {
            TextView e = text("ByteSwipe needs photo and video access to work.", 14, DEL2, fS); e.setGravity(Gravity.CENTER);
            e.setPadding(0, 0, 0, dp(12)); l.addView(e);
        }
        View btn = primary(denied ? "Open settings" : "Allow photos & videos", v -> {
            if (denied && !shouldShowRequestPermissionRationale(perms()[0])) {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            } else requestPermissions(perms(), REQ_PERM);
        });
        l.addView(btn);
        TextView n = text("Everything stays on your phone", 13, DIM, fR); n.setGravity(Gravity.CENTER); n.setPadding(0, dp(14), 0, 0);
        l.addView(n);
        setScreen("welcome", l);
    }

    // ---- Choose
    TextView statCount, statSize;
    LinearLayout typeRow, sortRow, bucketBox;
    View startBtn;

    void showChoose() {
        if (!loaded) { loadMedia(); return; }
        ScrollView sv = new ScrollView(this); sv.setFillViewport(true); sv.setVerticalScrollBarEnabled(false);
        LinearLayout l = col(); l.setPadding(dp(16), dp(22), dp(16), dp(8));
        sv.addView(l);

        LinearLayout head = row(); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(dp(4), 0, 0, 0);
        TextView h = text("ByteSwipe", 30, TXT, fX); h.setLetterSpacing(-0.03f);
        head.addView(h, new LinearLayout.LayoutParams(0, -2, 1));
        if (!deleteOrder.isEmpty()) {
            TextView dl = text(fmtInt(deleteOrder.size()), 14, TXT, fX); dl.setGravity(Gravity.CENTER);
            dl.setMinWidth(dp(44)); dl.setPadding(dp(8), 0, dp(8), 0);
            dl.setBackground(pill(0, ACC, dp(22), dp(3)));
            dl.setOnClickListener(v -> showReview());
            head.addView(dl, new LinearLayout.LayoutParams(-2, dp(44)));
        }
        l.addView(head);
        updateBox = col();
        l.addView(updateBox);
        renderUpdate();

        // stat bento: white "to swipe" + black "total size"
        LinearLayout stats = row();
        LinearLayout a = card(WHITE); a.addView(text("To swipe", 12, 0xFF777777, fS));
        statCount = text("0", 34, INK, fX); statCount.setLetterSpacing(-0.04f); fitOneLine(statCount, 34);
        a.addView(statCount, lp(-1, dp(42), 0, dp(22), 0, 0));
        a.addView(text("photos + videos", 12, 0xFF777777, fS), lp(-2, -2, 0, dp(4), 0, 0));
        LinearLayout b = card(SURF); b.addView(text("Total size", 12, SUB, fS));
        statSize = text("0", 34, TXT, fX); statSize.setLetterSpacing(-0.04f); fitOneLine(statSize, 30);
        b.addView(statSize, lp(-1, dp(42), 0, dp(22), 0, 0));
        sizeBar = new FrameLayout(this); sizeBar.setBackground(pill(0xFF333333, 0, dp(3)));
        sizeFill = new View(this); sizeFill.setBackground(pill(ACC, 0, dp(3)));
        sizeBar.addView(sizeFill, new FrameLayout.LayoutParams(0, -1));
        b.addView(sizeBar, lp(-1, dp(6), 0, dp(10), 0, 0));
        stats.addView(a, lp(0, -1, 1, 0, 0, dp(5)));
        stats.addView(b, lp(0, -1, 1, 0, dp(5), 0));
        l.addView(stats, lp(-1, -2, 0, dp(14), 0, 0));

        LinearLayout filt = card(SURF);
        filt.addView(text("Type", 12, SUB, fS));
        typeRow = row(); filt.addView(typeRow, lp(-1, -2, 0, dp(10), 0, 0));
        filt.addView(text("Sort", 12, SUB, fS), lp(-2, -2, 0, dp(12), 0, 0));
        sortRow = row(); filt.addView(sortRow, lp(-1, -2, 0, dp(10), 0, 0));
        l.addView(filt, lp(-1, -2, 0, dp(10), 0, 0));

        bucketBox = col(); bucketBox.setBackground(pill(SURF, 0, dp(26))); bucketBox.setPadding(dp(16), dp(4), dp(16), dp(4));
        l.addView(bucketBox, lp(-1, -2, 0, dp(10), 0, 0));

        int reviewed = kept.size();
        if (reviewed > 0) {
            TextView r = text("Already kept: " + fmtInt(reviewed) + " · Show them again", 13, SUB, fS);
            r.setPadding(dp(4), dp(16), dp(4), dp(4));
            r.setOnClickListener(v -> confirm("Show kept items again?", "The " + fmtInt(kept.size()) + " items you kept will come back into the pile.", "Show again", () -> {
                kept.clear(); save(); refreshChoose();
            }));
            l.addView(r);
        }
        final TextView ver = text("ByteSwipe " + updater.myName() + "  ·  Check for updates", 13, DIM, fS);
        ver.setGravity(Gravity.CENTER); ver.setPadding(0, dp(22), 0, dp(6));
        ver.setOnClickListener(v -> {
            ver.setText("Checking…");
            updater.check((info, err) -> {
                updateChecked = true; update = info;
                if (err != null) ver.setText(err);
                else if (info == null) ver.setText("ByteSwipe " + updater.myName() + "  ·  You're up to date");
                else { ver.setText("ByteSwipe " + updater.myName() + "  ·  Update available"); renderUpdate(); }
            });
        });
        l.addView(ver);
        if (!updateChecked) {
            updateChecked = true;
            updater.check((info, err) -> { if (info != null) { update = info; renderUpdate(); } });
        }

        LinearLayout page = col();
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout barBox = new FrameLayout(this);
        barBox.setPadding(dp(16), dp(10), dp(16), dp(20));
        barBox.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xF0000000, BG}));
        startBtn = button("Start swiping  →", WHITE, INK, v -> startSession());
        barBox.addView(startBtn, new FrameLayout.LayoutParams(-1, dp(58)));
        page.addView(barBox, new LinearLayout.LayoutParams(-1, -2));
        setScreen("choose", page);
        refreshChoose();
    }

    FrameLayout sizeBar; View sizeFill;

    LinearLayout card(int fill) {
        LinearLayout c = col(); c.setBackground(pill(fill, 0, dp(26))); c.setPadding(dp(16), dp(16), dp(16), dp(16)); return c;
    }

    TextView button(String s, int fill, int ink, View.OnClickListener l) {
        TextView t = text(s, 17, ink, fX); t.setGravity(Gravity.CENTER);
        t.setBackground(pill(fill, 0, dp(29)));
        t.setOnClickListener(v -> { press(v); l.onClick(v); });
        return t;
    }

    void renderUpdate() {
        if (updateBox == null) return;
        updateBox.removeAllViews();
        if (update == null) return;
        LinearLayout b = row(); b.setGravity(Gravity.CENTER_VERTICAL);
        b.setBackground(pill(ACC, 0, dp(26)));
        b.setPadding(dp(16), dp(14), dp(12), dp(14));
        LinearLayout t = col();
        t.addView(text("Update available", 12, 0xDDFFFFFF, fS));
        TextView un = text("ByteSwipe " + update.name, 17, Color.WHITE, fX); un.setPadding(0, dp(2), 0, 0); t.addView(un);
        final TextView sub = text(update.notes == null || update.notes.isEmpty() ? "Tap Update to install" : update.notes, 12, 0xDDFFFFFF, fR);
        sub.setPadding(0, dp(3), 0, 0); sub.setMaxLines(2); sub.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(sub);
        b.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        final TextView go = text("Update", 14, INK, fX); go.setGravity(Gravity.CENTER);
        go.setBackground(pill(WHITE, 0, dp(20))); go.setPadding(dp(16), 0, dp(16), 0);
        b.addView(go, new LinearLayout.LayoutParams(-2, dp(40)));
        go.setOnClickListener(v -> {
            press(v);
            go.setEnabled(false); go.setText("0%");
            updater.install(update, new Updater.Progress() {
                @Override public void onProgress(int pct) { go.setText(pct < 0 ? "…" : pct >= 100 ? "Installing" : pct + "%"); }
                @Override public void onFailed(String msg) { go.setEnabled(true); go.setText("Retry"); sub.setText(msg); }
            });
        });
        updateBox.addView(b, lp(-1, -2, 0, dp(14), 0, 0));
    }

    void refreshChoose() {
        if (typeRow == null) return;
        List<Media> forType = filtered(true);
        int photos = 0, videos = 0;
        for (Media m : all) {
            if (kept.contains(m.key()) || toDelete.contains(m.key())) continue;
            if (m.video) videos++; else photos++;
        }
        typeRow.removeAllViews();
        addChoice(typeRow, "All", type == TYPE_ALL, () -> { type = TYPE_ALL; refreshChoose(); });
        addChoice(typeRow, "Photos · " + fmtInt(photos), type == TYPE_PHOTO, () -> { type = TYPE_PHOTO; refreshChoose(); });
        addChoice(typeRow, "Videos · " + fmtInt(videos), type == TYPE_VIDEO, () -> { type = TYPE_VIDEO; refreshChoose(); });
        sortRow.removeAllViews();
        addChoice(sortRow, "Newest", sort == SORT_NEW, () -> { sort = SORT_NEW; refreshChoose(); });
        addChoice(sortRow, "Oldest", sort == SORT_OLD, () -> { sort = SORT_OLD; refreshChoose(); });
        addChoice(sortRow, "Largest", sort == SORT_BIG, () -> { sort = SORT_BIG; refreshChoose(); });

        // buckets for current type
        LinkedHashMap<String, long[]> bk = new LinkedHashMap<>();
        for (Media m : forType) {
            long[] v = bk.get(m.bucket); if (v == null) { v = new long[2]; bk.put(m.bucket, v); }
            v[0]++; v[1] += m.size;
        }
        List<Map.Entry<String, long[]>> es = new ArrayList<>(bk.entrySet());
        Collections.sort(es, (x, y) -> Long.compare(y.getValue()[0], x.getValue()[0]));
        bucketBox.removeAllViews();
        if (es.isEmpty()) {
            TextView t = text(all.isEmpty() ? "No photos or videos found." : "All done here. Nothing left to swipe.", 15, SUB, fR);
            t.setPadding(dp(18), dp(16), dp(18), dp(16)); bucketBox.addView(t);
        }
        for (int i = 0; i < es.size(); i++) {
            final String name = es.get(i).getKey(); long[] v = es.get(i).getValue();
            boolean on = !offBuckets.contains(name);
            LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(0, dp(13), 0, dp(13));
            TextView box = text(on ? "✓" : "", 12, Color.WHITE, fX); box.setGravity(Gravity.CENTER);
            box.setBackground(on ? pill(ACC, 0, dp(6)) : pill(0, 0xFF444444, dp(6), dp(2)));
            r.addView(box, new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView n = text(name, 15, on ? TXT : 0xFF777777, fS); n.setPadding(dp(12), 0, dp(8), 0); n.setSingleLine(true); n.setEllipsize(TextUtils.TruncateAt.END);
            r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
            r.addView(text(fmtInt(v[0]) + " · " + fmtSize(v[1]), 13, on ? SUB : DIM, fS));
            r.setOnClickListener(x -> { if (!offBuckets.remove(name)) offBuckets.add(name); refreshChoose(); });
            if (i > 0) { View line = new View(this); line.setBackgroundColor(LINE); bucketBox.addView(line, new LinearLayout.LayoutParams(-1, 1)); }
            bucketBox.addView(r);
        }
        List<Media> f = filtered(false);
        long sz = 0; for (Media m : f) sz += m.size;
        statCount.setText(fmtInt(f.size()));
        statSize.setText(fmtSizeExact(sz));
        long allSz = 0; for (Media m : all) allSz += m.size;
        final float frac = allSz == 0 ? 0 : Math.min(1f, sz / (float) allSz);
        sizeBar.post(() -> { sizeFill.getLayoutParams().width = Math.max(frac > 0 ? dp(6) : 0, (int) (sizeBar.getWidth() * frac)); sizeFill.requestLayout(); });
        startBtn.setEnabled(!f.isEmpty());
        startBtn.setAlpha(f.isEmpty() ? 0.4f : 1f);
    }

    void addChoice(LinearLayout row, String label, boolean on, Runnable r) {
        TextView c = chip(label, on, on ? INK : 0xFFDDDDDD);
        c.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(34)); p.rightMargin = dp(6);
        row.addView(c, p);
    }

    void startSession() {
        pile.clear(); pile.addAll(filtered(false));
        idx = 0; history.clear();
        if (pile.isEmpty()) return;
        showSwipe(true);
    }

    // ---- Swipe
    TextView progText, delChip;
    View progFill; FrameLayout progBar;
    FrameLayout stack;
    Card top, under;

    void showSwipe(boolean fresh) {
        LinearLayout l = col(); l.setPadding(dp(16), dp(16), dp(16), dp(20));
        LinearLayout bar = row(); bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 32, TXT, fB); back.setPadding(dp(4), 0, dp(14), dp(4));
        back.setOnClickListener(v -> showChoose());
        bar.addView(back);
        LinearLayout pc = col();
        progText = text("", 17, TXT, fX); pc.addView(progText);
        progBar = new FrameLayout(this); progBar.setBackground(pill(LINE, 0, dp(3)));
        progFill = new View(this); progFill.setBackground(pill(ACC, 0, dp(3)));
        progBar.addView(progFill, new FrameLayout.LayoutParams(0, -1));
        pc.addView(progBar, lp(-1, dp(6), 0, dp(8), 0, dp(4)));
        bar.addView(pc, new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(bar);

        stack = new FrameLayout(this); stack.setClipChildren(false);
        l.addView(stack, lp(-1, 0, 1, dp(16), 0, 0));
        ((LinearLayout.LayoutParams) stack.getLayoutParams()).weight = 1;

        // bottom row: Undo (text) beside the bin
        LinearLayout btns = row(); btns.setGravity(Gravity.CENTER_VERTICAL);
        TextView und = button("Undo", SURF, TXT, v -> undo());
        btns.addView(und, lp(0, dp(58), 1, 0, 0, dp(5)));
        // bin: icon + label grouped and centred together
        LinearLayout bin = row(); bin.setGravity(Gravity.CENTER);
        bin.setBackground(pill(ACC, 0, dp(29)));
        bin.setOnClickListener(v -> { press(v); showReview(); });
        ImageView bi = new ImageView(this); bi.setImageDrawable(new BinIcon(Color.WHITE));
        bin.addView(bi, new LinearLayout.LayoutParams(dp(20), dp(20)));
        delChip = text("", 16, Color.WHITE, fX); delChip.setSingleLine(true);
        delChip.setPadding(dp(10), 0, 0, 0);
        bin.addView(delChip, new LinearLayout.LayoutParams(-2, -2));
        btns.addView(bin, lp(0, dp(58), 1, 0, dp(5), 0));
        l.addView(btns, lp(-1, -2, 0, dp(16), 0, 0));

        setScreen("swipe", l);
        l.setClipChildren(false);
        top = new Card(); under = new Card();
        stack.addView(under.v, new FrameLayout.LayoutParams(-1, -1));
        stack.addView(top.v, new FrameLayout.LayoutParams(-1, -1));
        bindCards();
        updateBar();
    }

    /** Stroked trash-bin glyph, drawn natively (no emoji). */
    final class BinIcon extends Drawable {
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        BinIcon(int c) { p.setColor(c); p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeCap(android.graphics.Paint.Cap.ROUND); p.setStrokeJoin(android.graphics.Paint.Join.ROUND); }
        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds(); float s = b.width() / 24f;
            p.setStrokeWidth(2.4f * s);
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(4, 7); path.lineTo(20, 7);
            path.moveTo(9, 7); path.lineTo(9, 4); path.lineTo(15, 4); path.lineTo(15, 7);
            path.moveTo(6, 7); path.lineTo(7, 20); path.lineTo(17, 20); path.lineTo(18, 7);
            Matrix m = new Matrix(); m.setScale(s, s); m.postTranslate(b.left, b.top); path.transform(m);
            c.drawPath(path, p);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    void bindCards() {
        stopVideo();
        top.bind(idx < pile.size() ? pile.get(idx) : null);
        under.bind(idx + 1 < pile.size() ? pile.get(idx + 1) : null);
        resetCard(top, 1f); resetCard(under, 0.94f);
        under.v.setTranslationY(dp(14)); under.v.setAlpha(0.6f);
        top.attachTouch(); under.v.setOnTouchListener(null);
        prefetch();
        startVideoIfNeeded();
    }

    void resetCard(Card c, float s) {
        c.v.setTranslationX(0); c.v.setTranslationY(0); c.v.setRotation(0); c.v.setScaleX(s); c.v.setScaleY(s); c.v.setAlpha(1f);
        c.stampKeep.setAlpha(0); c.stampDel.setAlpha(0);
        c.v.setVisibility(c.m == null ? View.INVISIBLE : View.VISIBLE);
    }

    void prefetch() {
        for (int i = idx + 2; i < Math.min(pile.size(), idx + 5); i++) loader.prefetch(pile.get(i), cardPx);
    }

    void updateBar() {
        if (progText == null) return;
        int n = pile.size();
        android.text.SpannableString ps = new android.text.SpannableString(fmtInt(Math.min(idx + 1, n)) + " of " + fmtInt(n));
        int cut = fmtInt(Math.min(idx + 1, n)).length();
        ps.setSpan(new android.text.style.ForegroundColorSpan(0xFF777777), cut, ps.length(), 0);
        progText.setText(ps);
        progBar.post(() -> {
            int w = progBar.getWidth();
            progFill.getLayoutParams().width = n == 0 ? 0 : Math.max(dp(6), (int) (w * (idx / (float) n)));
            progFill.requestLayout();
        });
        long sz = 0; for (String k : deleteOrder) { Media m = byKey.get(k); if (m != null) sz += m.size; }
        delChip.setText(deleteOrder.isEmpty() ? "Wipe" : fmtInt(deleteOrder.size()) + " · " + fmtSize(sz));
    }

    boolean animating = false;

    void fling(int dir) {
        if (animating || top == null || top.m == null) return;
        animating = true;
        final Card gone = top;
        final Media m = gone.m;
        gone.stampKeep.animate().alpha(dir > 0 ? 1 : 0).setDuration(90).start();
        gone.stampDel.animate().alpha(dir < 0 ? 1 : 0).setDuration(90).start();
        float tx = dir * screenW * 1.4f;
        gone.v.animate().translationX(tx).translationY(gone.v.getTranslationY() + dp(40)).rotation(dir * 22)
                .setDuration(230).setInterpolator(new DecelerateInterpolator()).setListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                gone.v.animate().setListener(null);
                decide(m, dir > 0);
                // promote the under card instantly (it already shows the next item)
                Card next = under;
                top = next; under = gone;
                stack.removeView(gone.v); stack.addView(gone.v, 0);
                under.bind(idx + 1 < pile.size() ? pile.get(idx + 1) : null);
                resetCard(under, 0.94f); under.v.setTranslationY(dp(14)); under.v.setAlpha(0.6f);
                under.v.setOnTouchListener(null);
                top.attachTouch();
                top.v.animate().scaleX(1f).scaleY(1f).translationY(0).alpha(1f).setDuration(160).setListener(null).start();
                animating = false;
                prefetch();
                updateBar();
                if (idx >= pile.size()) { finishPile(); return; }
                startVideoIfNeeded();
            }
        }).start();
        stopVideo();
        // under card rises while the top one flies off
        under.v.animate().scaleX(1f).scaleY(1f).translationY(0).alpha(1f).setDuration(230).start();
    }

    void decide(Media m, boolean keep) {
        if (keep) kept.add(m.key());
        else if (toDelete.add(m.key())) deleteOrder.add(m.key());
        history.add(new String[]{m.key(), keep ? "k" : "d"});
        idx++;
        save();
    }

    void undo() {
        if (animating || history.isEmpty()) return;
        String[] h = history.remove(history.size() - 1);
        if ("k".equals(h[1])) kept.remove(h[0]); else { toDelete.remove(h[0]); deleteOrder.remove(h[0]); }
        idx = Math.max(0, idx - 1);
        save();
        bindCards();
        int dir = "k".equals(h[1]) ? 1 : -1;
        top.v.setTranslationX(dir * screenW); top.v.setRotation(dir * 18);
        top.v.animate().translationX(0).rotation(0).setDuration(260).setInterpolator(new OvershootInterpolator(0.8f)).setListener(null).start();
        updateBar();
    }

    void finishPile() {
        stopVideo();
        if (!deleteOrder.isEmpty()) showReview(); else showDone(0, 0, true);
    }

    /** A swipe card view: image, optional video surface, stamps, info strip. */
    final class Card {
        final FrameLayout v = new FrameLayout(MainActivity.this);
        final ImageView img = new ImageView(MainActivity.this);
        final FrameLayout videoHost = new FrameLayout(MainActivity.this);
        final TextView stampKeep, stampDel, playChip, name, meta1, meta2;
        final TextView[] keys = new TextView[6], vals = new TextView[6];
        Media m;

        Card() {
            v.setBackground(pill(SURF, 0, dp(30)));
            v.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline o) { o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(30)); }
            });
            v.setClipToOutline(true);
            v.setElevation(dp(10));
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            v.addView(img, new FrameLayout.LayoutParams(-1, -1));
            v.addView(videoHost, new FrameLayout.LayoutParams(-1, -1));

            playChip = chip("", false, TXT);
            playChip.setBackground(pill(0xCC000000, 0, dp(17)));
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-2, dp(34), Gravity.TOP | Gravity.START);
            pp.setMargins(dp(16), dp(16), 0, 0);
            v.addView(playChip, pp);

            stampKeep = stamp("KEEP", KEEP, -14, Gravity.TOP | Gravity.START);
            stampDel = stamp("DELETE", DEL2, 14, Gravity.TOP | Gravity.END);

            // white info card: name + 3x2 grid (date, time, size / res, length, folder)
            LinearLayout info = col();
            info.setBackground(pill(WHITE, 0, dp(22)));
            info.setPadding(dp(16), dp(14), dp(16), dp(14));
            info.setElevation(dp(4));
            name = text("", 16, INK, fX); name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            info.addView(name);
            meta1 = null; meta2 = null;
            for (int r = 0; r < 2; r++) {
                LinearLayout rw = row();
                for (int c = 0; c < 3; c++) {
                    LinearLayout cell = col();
                    TextView k = text("", 11, 0xFF888888, fS);
                    TextView vv = text("", 13, INK, fB); vv.setSingleLine(true); vv.setEllipsize(TextUtils.TruncateAt.END); vv.setPadding(0, dp(2), dp(6), 0);
                    cell.addView(k); cell.addView(vv);
                    keys[r * 3 + c] = k; vals[r * 3 + c] = vv;
                    rw.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
                }
                info.addView(rw, lp(-1, -2, 0, dp(10), 0, 0));
            }
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            ip.setMargins(dp(10), 0, dp(10), dp(10));
            v.addView(info, ip);
        }

        TextView stamp(String s, int c, float rot, int grav) {
            TextView t = text(s, 30, c, fX);
            t.setPadding(dp(14), dp(2), dp(14), dp(4));
            t.setBackground(pill(0x33000000, c, dp(12), dp(4)));
            t.setRotation(rot); t.setAlpha(0);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, grav);
            p.setMargins(dp(26), dp(70), dp(26), 0);
            v.addView(t, p);
            return t;
        }

        void bind(Media nm) {
            m = nm;
            videoHost.removeAllViews();
            if (m == null) { img.setImageDrawable(null); return; }
            loader.into(img, m, cardPx);
            name.setText(m.name);
            Date d = new Date(m.date);
            String date = m.date > 0 ? new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(d) : "No date";
            String time = m.date > 0 ? new SimpleDateFormat("h:mm a", Locale.ENGLISH).format(d) : "";
            String res = m.w > 0 && m.h > 0 ? m.w + "×" + m.h : "—";
            String[] k = {"Date", "Time", "Size", "Resolution", m.video ? "Length" : "Type", "Folder"};
            String[] vv = {date, time.isEmpty() ? "—" : time, fmtSize(m.size), res,
                    m.video ? (m.duration > 0 ? fmtDur(m.duration) : "—") : "Photo", m.bucket == null ? "—" : m.bucket};
            for (int i = 0; i < 6; i++) { keys[i].setText(k[i]); vals[i].setText(vv[i]); vals[i].setTextColor(i == 2 ? ACC : INK); }
            playChip.setVisibility(m.video ? View.VISIBLE : View.GONE);
            setPlayChip();
        }

        void setPlayChip() {
            if (m == null || !m.video) return;
            playChip.setText((muted ? "🔇  " : "🔊  ") + (m.duration > 0 ? fmtDur(m.duration) + " · " : "") + (muted ? "tap for sound" : "sound on"));
        }

        void attachTouch() {
            final int slop = ViewConfiguration.get(MainActivity.this).getScaledTouchSlop();
            v.setOnTouchListener(new View.OnTouchListener() {
                float sx, sy; boolean drag; VelocityTracker vt;
                @Override public boolean onTouch(View view, MotionEvent e) {
                    if (animating || m == null) return true;
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            sx = e.getRawX(); sy = e.getRawY(); drag = false;
                            vt = VelocityTracker.obtain(); vt.addMovement(e);
                            v.animate().cancel();
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            if (vt != null) vt.addMovement(e);
                            float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                            if (!drag && Math.hypot(dx, dy) > slop) drag = true;
                            if (drag) {
                                v.setTranslationX(dx); v.setTranslationY(dy * 0.25f); v.setRotation(dx / 22f);
                                float p = Math.min(1f, Math.abs(dx) / (screenW * 0.28f));
                                stampKeep.setAlpha(dx > 0 ? p : 0); stampDel.setAlpha(dx < 0 ? p : 0);
                                float s = 0.94f + 0.06f * p;
                                under.v.setScaleX(s); under.v.setScaleY(s); under.v.setTranslationY(dp(14) * (1 - p)); under.v.setAlpha(0.6f + 0.4f * p);
                            }
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL: {
                            float dx = e.getRawX() - sx;
                            float vx = 0;
                            if (vt != null) { vt.addMovement(e); vt.computeCurrentVelocity(1000); vx = vt.getXVelocity(); vt.recycle(); vt = null; }
                            if (!drag) { if (e.getActionMasked() == MotionEvent.ACTION_UP) onTap(); return true; }
                            boolean far = Math.abs(dx) > screenW * 0.28f;
                            boolean fast = Math.abs(vx) > dp(900) && Math.signum(vx) == Math.signum(dx);
                            if (far || fast) fling(dx > 0 ? 1 : -1);
                            else {
                                v.animate().translationX(0).translationY(0).rotation(0).setDuration(240)
                                        .setInterpolator(new OvershootInterpolator(1.1f)).setListener(null).start();
                                stampKeep.animate().alpha(0).setDuration(150).start();
                                stampDel.animate().alpha(0).setDuration(150).start();
                                under.v.animate().scaleX(0.94f).scaleY(0.94f).translationY(dp(14)).alpha(0.6f).setDuration(240).start();
                            }
                            return true;
                        }
                    }
                    return false;
                }
            });
        }

        void onTap() {
            if (m != null && m.video) {
                muted = !muted; save(); setPlayChip();
                if (player != null) try { player.setVolume(muted ? 0 : 1, muted ? 0 : 1); } catch (Throwable ignored) {}
            }
        }
    }

    // ---- video playback on the top card only
    MediaPlayer player;
    TextureView texture;

    void startVideoIfNeeded() {
        stopVideo();
        if (top == null || top.m == null || !top.m.video || !"swipe".equals(screen)) return;
        final Card c = top;
        final Media m = c.m;
        final TextureView tv = new TextureView(this);
        tv.setAlpha(0f);
        texture = tv;
        c.videoHost.addView(tv, new FrameLayout.LayoutParams(-1, -1));
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (texture != tv || c.m != m) return;
                MediaPlayer mp = new MediaPlayer();
                player = mp;
                try {
                    mp.setDataSource(MainActivity.this, m.uri);
                    mp.setSurface(new Surface(st));
                    mp.setLooping(true);
                    mp.setOnPreparedListener(p -> {
                        if (player != p) return;
                        p.setVolume(muted ? 0 : 1, muted ? 0 : 1);
                        fitVideo(tv, p.getVideoWidth(), p.getVideoHeight());
                        p.start();
                        tv.animate().alpha(1f).setDuration(150).start();
                    });
                    mp.setOnErrorListener((p, a, b) -> true);
                    mp.prepareAsync();
                } catch (Throwable t) { stopVideo(); }
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { if (player != null) try { fitVideo(tv, player.getVideoWidth(), player.getVideoHeight()); } catch (Throwable ignored) {} }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
    }

    void fitVideo(TextureView tv, int vw, int vh) {
        int w = tv.getWidth(), h = tv.getHeight();
        if (vw <= 0 || vh <= 0 || w == 0 || h == 0) return;
        float s = Math.min(w / (float) vw, h / (float) vh);
        Matrix mx = new Matrix();
        mx.setScale(vw * s / w, vh * s / h, w / 2f, h / 2f);
        tv.setTransform(mx);
    }

    void stopVideo() {
        MediaPlayer p = player; player = null;
        if (p != null) { try { p.stop(); } catch (Throwable ignored) {} try { p.release(); } catch (Throwable ignored) {} }
        if (texture != null) { ViewGroup g = (ViewGroup) texture.getParent(); if (g != null) g.removeView(texture); texture = null; }
    }

    // ---- Review
    final Set<String> rescued = new HashSet<>();
    TextView freeText; TextView delBtn;
    List<Media> reviewList = new ArrayList<>();

    void showReview() {
        stopVideo();
        rescued.clear();
        reviewList = new ArrayList<>();
        for (String k : deleteOrder) { Media m = byKey.get(k); if (m != null) reviewList.add(m); }
        LinearLayout l = col(); l.setPadding(dp(16), dp(20), dp(16), dp(20));
        LinearLayout head = row(); head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 32, TXT, fB); back.setPadding(dp(4), 0, dp(12), dp(4));
        back.setOnClickListener(v -> onBackPressed());
        head.addView(back);
        head.addView(text("Delete list", 28, TXT, fX));
        l.addView(head);

        LinearLayout stats = row();
        LinearLayout a = card(ACC); a.addView(text("Items", 12, 0xDDFFFFFF, fS));
        countText = text("0", 34, Color.WHITE, fX); fitOneLine(countText, 34); a.addView(countText, lp(-1, dp(42), 0, dp(18), 0, 0));
        LinearLayout b = card(WHITE); b.addView(text("You'll free", 12, 0xFF777777, fS));
        freeText = text("", 34, INK, fX); fitOneLine(freeText, 30); b.addView(freeText, lp(-1, dp(42), 0, dp(18), 0, 0));
        stats.addView(a, lp(0, -2, 1, 0, 0, dp(5)));
        stats.addView(b, lp(0, -2, 1, 0, dp(5), 0));
        l.addView(stats, lp(-1, -2, 0, dp(14), 0, 0));

        LinearLayout gridCard = col(); gridCard.setBackground(pill(SURF, 0, dp(26))); gridCard.setPadding(dp(10), dp(10), dp(10), dp(8));
        final GridView g = new GridView(this);
        g.setNumColumns(3); g.setHorizontalSpacing(dp(8)); g.setVerticalSpacing(dp(8));
        g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH); g.setSelector(new GradientDrawable());
        g.setVerticalScrollBarEnabled(false);
        final int tile = (screenW - dp(32) - dp(20) - dp(16)) / 3;
        final BaseAdapter ad = new BaseAdapter() {
            @Override public int getCount() { return reviewList.size(); }
            @Override public Object getItem(int i) { return reviewList.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View cv, ViewGroup parent) {
                Tile t = cv instanceof Tile ? (Tile) cv : new Tile(tile);
                Media m = reviewList.get(i);
                t.bind(m, rescued.contains(m.key()));
                return t;
            }
        };
        g.setAdapter(ad);
        g.setOnItemClickListener((p, view, i, id) -> {
            Media m = reviewList.get(i);
            if (!rescued.remove(m.key())) rescued.add(m.key());
            ((Tile) view).bind(m, rescued.contains(m.key()));
            updateReviewPanel();
        });
        gridCard.addView(g, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = text(reviewList.isEmpty() ? "Nothing here yet. Swipe left on what you don't need." : "Tap a photo to keep it instead", 12, SUB, fS);
        hint.setGravity(Gravity.CENTER); hint.setPadding(0, dp(8), 0, dp(2));
        gridCard.addView(hint);
        l.addView(gridCard, lp(-1, 0, 1, dp(10), 0, 0));

        TextView note = text(Build.VERSION.SDK_INT >= 30 ? "Goes to Trash · recoverable for 30 days" : "Deleted permanently from this phone", 12, SUB, fS);
        note.setGravity(Gravity.CENTER); note.setPadding(0, dp(12), 0, dp(10));
        l.addView(note);
        delBtn = button("", ACC, Color.WHITE, v -> doDelete());
        l.addView(delBtn, new LinearLayout.LayoutParams(-1, dp(58)));
        if (idx < pile.size() && !pile.isEmpty()) {
            TextView more = text("Keep swiping (" + fmtInt(pile.size() - idx) + " left)", 14, TXT, fB);
            more.setGravity(Gravity.CENTER); more.setPadding(0, dp(14), 0, dp(2));
            more.setOnClickListener(v -> showSwipe(false));
            l.addView(more);
        }
        setScreen("review", l);
        updateReviewPanel();
    }

    TextView countText;

    void updateReviewPanel() {
        long sz = 0; int n = 0;
        for (Media m : reviewList) if (!rescued.contains(m.key())) { sz += m.size; n++; }
        freeText.setText(fmtSize(sz));
        countText.setText(fmtInt(n));
        delBtn.setText(n == 0 ? (reviewList.isEmpty() ? "Nothing to delete" : "Keep all") : "Delete all " + fmtInt(n));
        delBtn.setAlpha(reviewList.isEmpty() ? 0.4f : 1f);
        delBtn.setEnabled(!reviewList.isEmpty());
    }

    final class Tile extends FrameLayout {
        final ImageView iv = new ImageView(MainActivity.this);
        final TextView lab, check;
        Tile(int size) {
            super(MainActivity.this);
            setLayoutParams(new GridView.LayoutParams(-1, size));
            setBackground(pill(0xFF262626, 0, dp(16)));
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline o) { o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(16)); }
            });
            setClipToOutline(true);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(iv, new LayoutParams(-1, -1));
            View sh = new View(MainActivity.this);
            sh.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0x99000000}));
            addView(sh, new LayoutParams(-1, dp(40), Gravity.BOTTOM));
            lab = text("", 11, Color.WHITE, fB);
            LayoutParams lp = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START); lp.setMargins(dp(8), 0, 0, dp(6));
            addView(lab, lp);
            check = text("✓", 30, KEEP, fX); check.setGravity(Gravity.CENTER);
            check.setBackground(pill(0xB3000000, KEEP, dp(16), dp(3)));
            addView(check, new LayoutParams(-1, -1));
        }
        void bind(Media m, boolean keep) {
            loader.into(iv, m, 320);
            lab.setText((m.video ? "▶ " : "") + fmtSize(m.size));
            check.setVisibility(keep ? VISIBLE : GONE);
        }
    }

    // ---- deleting
    final List<Media> pendingDelete = new ArrayList<>();
    long freedTotal = 0; int deletedTotal = 0;

    void doDelete() {
        List<Media> go = new ArrayList<>();
        for (Media m : reviewList) if (!rescued.contains(m.key())) go.add(m);
        // rescued go to kept
        for (String k : rescued) { kept.add(k); toDelete.remove(k); deleteOrder.remove(k); }
        save();
        if (go.isEmpty()) { showDone(0, 0, false); return; }
        pendingDelete.clear(); pendingDelete.addAll(go);
        freedTotal = 0; deletedTotal = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            List<Uri> uris = new ArrayList<>();
            for (Media m : go) uris.add(m.uri);
            try {
                PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, true);
                startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
            } catch (IntentSender.SendIntentException | RuntimeException e) {
                toast("Couldn't delete: " + e.getMessage());
            }
        } else {
            delBtn.setEnabled(false); delBtn.setText("Deleting…");
            Executors.newSingleThreadExecutor().execute(() -> {
                final List<Media> ok = new ArrayList<>();
                for (Media m : go) {
                    try { if (getContentResolver().delete(m.uri, null, null) > 0) ok.add(m); } catch (Throwable ignored) {}
                }
                ui.post(() -> afterDelete(ok));
            });
        }
    }

    @Override protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (rc != REQ_DELETE) return;
        if (res == RESULT_OK) afterDelete(new ArrayList<>(pendingDelete));
        else showReview();
    }

    void afterDelete(List<Media> ok) {
        long sz = 0;
        Set<String> keys = new HashSet<>();
        for (Media m : ok) { sz += m.size; keys.add(m.key()); }
        toDelete.removeAll(keys); deleteOrder.removeAll(keys);
        List<Media> keep = new ArrayList<>();
        for (Media m : all) if (!keys.contains(m.key())) keep.add(m);
        all.clear(); all.addAll(keep);
        for (String k : keys) byKey.remove(k);
        save();
        showDone(ok.size(), sz, false);
    }

    // ---- Done
    void showDone(int n, long sz, boolean nothingToDelete) {
        LinearLayout l = col(); l.setPadding(dp(24), dp(40), dp(24), dp(28));
        LinearLayout mid = col(); mid.setGravity(Gravity.CENTER);
        TextView ok = text("✓", 46, Color.WHITE, fX); ok.setGravity(Gravity.CENTER); ok.setBackground(pill(ACC, 0, dp(48)));
        ok.setElevation(dp(12));
        mid.addView(ok, new LinearLayout.LayoutParams(dp(96), dp(96)));
        TextView big = text(nothingToDelete ? "All caught up" : fmtSize(sz), 44, TXT, fX); big.setPadding(0, dp(26), 0, 0);
        mid.addView(big);
        TextView s = text(nothingToDelete ? "You kept everything in this pile." : (n == 0 ? "Nothing deleted. Everything was kept." : "freed up · " + fmtInt(n) + (n == 1 ? " item" : " items") + " deleted"), 16, SUB, fR);
        s.setGravity(Gravity.CENTER); s.setPadding(0, dp(8), 0, 0);
        mid.addView(s);
        LinearLayout stats = row();
        LinearLayout s1 = card(WHITE); s1.addView(text("Kept so far", 12, 0xFF777777, fS)); TextView k1 = text(fmtInt(kept.size()), 30, INK, fX); fitOneLine(k1, 30); s1.addView(k1, lp(-1, dp(38), 0, dp(14), 0, 0));
        LinearLayout s2 = card(SURF); s2.addView(text("Left to swipe", 12, SUB, fS)); TextView k2 = text(fmtInt(filteredCountAll()), 30, TXT, fX); fitOneLine(k2, 30); s2.addView(k2, lp(-1, dp(38), 0, dp(14), 0, 0));
        stats.addView(s1, lp(0, -2, 1, 0, 0, dp(5))); stats.addView(s2, lp(0, -2, 1, 0, dp(5), 0));
        mid.addView(stats, lp(-1, -2, 0, dp(30), 0, 0));
        l.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1));
        l.addView(button("Swipe more  →", WHITE, INK, v -> showChoose()), new LinearLayout.LayoutParams(-1, dp(58)));
        setScreen("done", l);
        ok.setScaleX(0.4f); ok.setScaleY(0.4f);
        ok.animate().scaleX(1).scaleY(1).setDuration(380).setInterpolator(new OvershootInterpolator(2f)).start();
    }

    int filteredCountAll() {
        int c = 0; for (Media m : all) if (!kept.contains(m.key()) && !toDelete.contains(m.key())) c++; return c;
    }

    LinearLayout stat(String big, String small) {
        LinearLayout c = col(); c.setGravity(Gravity.CENTER);
        c.addView(text(big, 24, TXT, fX)); c.addView(text(small, 13, SUB, fR));
        return c;
    }

    // ---------------------------------------------------------------- UI helpers
    int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())); }

    LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); return l; }
    View space(int w) { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(w, 1)); return v; }

    LinearLayout.LayoutParams lp(int w, int h, float wt, int top, int l, int r) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, wt); p.topMargin = top; p.leftMargin = l; p.rightMargin = r; return p;
    }

    FrameLayout.LayoutParams fl(int w, int h, int g, int dx, int dy) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, g);
        if (dx > 0) p.leftMargin = dx * 2; else if (dx < 0) p.rightMargin = -dx * 2;
        p.topMargin = dy; return p;
    }

    TextView text(String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color); t.setTypeface(tf);
        t.setIncludeFontPadding(false); return t;
    }

    TextView label(String s) {
        TextView t = text(s.toUpperCase(Locale.ENGLISH), 12, SUB, fB); t.setLetterSpacing(0.1f);
        t.setPadding(dp(4), dp(20), 0, dp(10)); return t;
    }

    TextView chip(String s, boolean on, int color) {
        TextView t = text(s, 14, color, fS); t.setGravity(Gravity.CENTER); t.setPadding(dp(14), 0, dp(14), 0);
        t.setTextSize(13); t.setTypeface(fB); t.setPadding(dp(13), 0, dp(13), 0);
        t.setMinHeight(dp(34));
        t.setBackground(on ? pill(WHITE, 0, dp(17)) : pill(PILL, 0, dp(17)));
        return t;
    }

    View primary(String s, View.OnClickListener l) {
        TextView t = text(s, 17, Color.WHITE, fB); t.setGravity(Gravity.CENTER);
        t.setBackground(grad(dp(29)));
        t.setElevation(dp(8));
        t.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(58)));
        t.setOnClickListener(v -> { press(v); l.onClick(v); });
        return t;
    }

    View roundBtn(String s, int c, int size, View.OnClickListener l) {
        TextView t = text(s, size > dp(60) ? 28 : 22, c, fX); t.setGravity(Gravity.CENTER);
        t.setBackground(pill((c & 0x00FFFFFF) | 0x24000000, c, size / 2, size > dp(60) ? dp(2) : dp(1)));
        t.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        t.setOnClickListener(v -> { press(v); l.onClick(v); });
        return t;
    }

    void press(View v) {
        v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(70).withEndAction(() -> v.animate().scaleX(1).scaleY(1).setDuration(120).start()).start();
    }

    View logo(int size) {
        ImageView iv = new ImageView(this);
        try { iv.setImageDrawable(getPackageManager().getApplicationIcon(getPackageName())); } catch (Throwable ignored) {}
        iv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return iv;
    }

    GradientDrawable pill(int fill, int stroke, int radius) { return pill(fill, stroke, radius, dp(1)); }

    GradientDrawable pill(int fill, int stroke, int radius, int sw) {
        GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(radius);
        if (stroke != 0) g.setStroke(sw, stroke);
        return g;
    }

    GradientDrawable acrylic(int r) { return pill(SURF, STROKE, r); }

    GradientDrawable grad(int r) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{ACC1, ACC2});
        g.setCornerRadius(r); return g;
    }

    GradientDrawable round(int a, int b, int r) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{a, b});
        g.setCornerRadius(r); return g;
    }

    Drawable glow() {
        GradientDrawable base = new GradientDrawable(); base.setColor(BG);
        if (BG == 0xFF000000) return base;
        GradientDrawable g1 = new GradientDrawable(); g1.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g1.setColors(new int[]{0x386C8CFF, 0x00000000}); g1.setGradientRadius(dp(380)); g1.setGradientCenter(0.15f, -0.05f);
        GradientDrawable g2 = new GradientDrawable(); g2.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g2.setColors(new int[]{0x28B46CFF, 0x00000000}); g2.setGradientRadius(dp(340)); g2.setGradientCenter(1.05f, 1.05f);
        return new LayerDrawable(new Drawable[]{base, g1, g2});
    }

    void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show(); }

    void confirm(String title, String msg, String yes, Runnable r) {
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title).setMessage(msg).setPositiveButton(yes, (d, w) -> r.run()).setNegativeButton("Cancel", null).show();
    }

    // ---------------------------------------------------------------- formatting
    static String fmtSize(long b) {
        if (b < 1024) return b + " B";
        double k = b / 1024.0; if (k < 1024) return String.format(Locale.ENGLISH, "%.0f KB", k);
        double m = k / 1024.0; if (m < 1024) return String.format(Locale.ENGLISH, m < 10 ? "%.1f MB" : "%.0f MB", m);
        return String.format(Locale.ENGLISH, "%.1f GB", m / 1024.0);
    }

    static String fmtSizeExact(long b) {
        if (b < 1024L * 1024 * 1024) return fmtSize(b);
        return String.format(Locale.ENGLISH, "%.2f GB", b / 1073741824.0);
    }

    void fitOneLine(TextView t, int max) {
        t.setSingleLine(true); t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(14, max, 1, TypedValue.COMPLEX_UNIT_SP);
    }

    static String fmtInt(long n) { return String.format(Locale.ENGLISH, "%,d", n); }

    static String fmtDur(long ms) {
        long s = ms / 1000; long h = s / 3600; long m = (s % 3600) / 60; s = s % 60;
        return h > 0 ? String.format(Locale.ENGLISH, "%d:%02d:%02d", h, m, s) : String.format(Locale.ENGLISH, "%d:%02d", m, s);
    }
}
