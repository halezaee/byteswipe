package my.hale.byteswipe;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/** Background bitmap loader with an in-memory LRU cache. Keeps decoding off the UI thread. */
final class Loader {
    interface Done { void onBitmap(Bitmap b); }

    private final ContentResolver cr;
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService big, small;
    private final LruCache<String, Bitmap> cache;

    Loader(Context c) {
        ctx = c.getApplicationContext();
        cr = ctx.getContentResolver();
        ThreadFactory tf = r -> { Thread t = new Thread(r, "bs-load"); t.setPriority(Thread.NORM_PRIORITY - 1); return t; };
        big = Executors.newFixedThreadPool(2, tf);
        small = Executors.newFixedThreadPool(3, tf);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        cache = new LruCache<String, Bitmap>(maxKb / 5) {
            @Override protected int sizeOf(String k, Bitmap b) { return Math.max(1, b.getAllocationByteCount() / 1024); }
        };
    }

    Bitmap cached(Media m, int px) { return cache.get(m.key() + "@" + px); }

    /** Load m at roughly px on its long side. Callback runs on the main thread. */
    void load(final Media m, final int px, final Done done) {
        final String k = m.key() + "@" + px;
        Bitmap hit = cache.get(k);
        if (hit != null) { if (done != null) done.onBitmap(hit); return; }
        (px > 400 ? big : small).execute(() -> {
            Bitmap b = null;
            try { b = decode(m, px); } catch (Throwable ignored) {}
            if (b != null) cache.put(k, b);
            final Bitmap fb = b;
            if (done != null) main.post(() -> done.onBitmap(fb));
        });
    }

    /** Warm the cache without a callback. */
    void prefetch(Media m, int px) { if (cache.get(m.key() + "@" + px) == null) load(m, px, null); }

    /** Bind into an ImageView, ignoring stale results when the view was rebound. */
    void into(final ImageView iv, final Media m, int px) {
        iv.setTag(m.key());
        Bitmap hit = cached(m, px);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(null);
        load(m, px, b -> { if (b != null && m.key().equals(iv.getTag())) iv.setImageBitmap(b); });
    }

    private Bitmap decode(Media m, int px) throws Exception {
        if (Build.VERSION.SDK_INT >= 29 && (m.video || px <= 400)) {
            try { return cr.loadThumbnail(m.uri, new Size(px, px), null); } catch (Throwable ignored) {}
        }
        if (m.video) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(ctx, m.uri);
                Bitmap f = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                return f == null ? null : scale(f, px);
            } finally { try { r.release(); } catch (Throwable ignored) {} }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.Source src = ImageDecoder.createSource(cr, m.uri);
            return ImageDecoder.decodeBitmap(src, (dec, info, s) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                int sample = 1;
                while (Math.max(w, h) / (sample * 2) >= px) sample *= 2;
                dec.setTargetSampleSize(sample);
                if (px <= 400) dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }
        // API 26-27
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(m.uri)) { BitmapFactory.decodeStream(in, null, o); }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= px) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap b;
        try (InputStream in = cr.openInputStream(m.uri)) { b = BitmapFactory.decodeStream(in, null, o); }
        if (b == null) return null;
        int rot = 0;
        try (InputStream in = cr.openInputStream(m.uri)) {
            int ori = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            rot = ori == 6 ? 90 : ori == 3 ? 180 : ori == 8 ? 270 : 0;
        } catch (Throwable ignored) {}
        if (rot != 0) {
            Matrix mx = new Matrix(); mx.postRotate(rot);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), mx, true);
        }
        return b;
    }

    private static Bitmap scale(Bitmap b, int px) {
        int l = Math.max(b.getWidth(), b.getHeight());
        if (l <= px) return b;
        float s = px / (float) l;
        return Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true);
    }

}
