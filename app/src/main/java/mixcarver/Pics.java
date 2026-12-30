package mixcarver;

import android.graphics.*;

import java.io.ByteArrayOutputStream;

/** Cuts and saves pictures. */
final class Pics {
    private Pics() { }

    static Bitmap read(byte[] b) { return b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length); }

    /** A small one for the lists. */
    static Bitmap read(byte[] b, int size) {
        if (b == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= size) o.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(b, 0, b.length, o);
    }

    /** The part (x, y, w, h) as a JPEG of at most the given size, on white. */
    static byte[] jpeg(Bitmap b, int x, int y, int w, int h, int max, int quality) {
        double by = Math.min(1, (double) max / Math.max(w, h));
        int ow = Math.max(1, (int) Math.round(w * by)), oh = Math.max(1, (int) Math.round(h * by));
        Bitmap o = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(o);
        c.drawColor(Color.WHITE);
        c.drawBitmap(b, new Rect(x, y, x + w, y + h), new Rect(0, 0, ow, oh), new Paint(Paint.FILTER_BITMAP_FLAG));
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        o.compress(Bitmap.CompressFormat.JPEG, quality, s);
        o.recycle();
        return s.toByteArray();
    }
}
