package my.hale.byteswipe;

import android.net.Uri;

/** One photo or video from MediaStore. */
final class Media {
    final long id;
    final boolean video;
    final Uri uri;
    final String name;
    final long size;      // bytes
    final long date;      // ms epoch (taken, else added)
    final int w, h;
    final long duration;  // ms, videos only
    final String bucket;

    Media(long id, boolean video, Uri uri, String name, long size, long date, int w, int h, long duration, String bucket) {
        this.id = id; this.video = video; this.uri = uri; this.name = name == null ? "" : name;
        this.size = size; this.date = date; this.w = w; this.h = h; this.duration = duration;
        this.bucket = bucket == null || bucket.isEmpty() ? "Other" : bucket;
    }

    /** Stable key used in saved lists. */
    String key() { return (video ? "v" : "i") + id; }
}
