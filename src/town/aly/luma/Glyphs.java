package town.aly.luma;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;

import java.io.*;
import java.util.*;

/** Tinted duotone masks. Phosphor Icons, MIT, see assets/Phosphor-MIT.txt. */
final class Glyphs {
    private static final Map<String, Bitmap> cache = new HashMap<>();
    private final Context context;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private final Map<Integer, ColorFilter> tints = new HashMap<>();

    Glyphs(Context context) {
        this.context = context.getApplicationContext();
    }

    static synchronized Bitmap bitmap(Context context, String file) {
        Bitmap result = cache.get(file);
        if (result != null) return result;
        try (InputStream in = context.getAssets().open(file + ".png")) {
            result = BitmapFactory.decodeStream(in);
            if (result == null) throw new IOException(file);
            result.prepareToDraw();
            cache.put(file, result);
            return result;
        } catch (IOException invalid) {
            throw new IllegalStateException("Missing packaged image " + file, invalid);
        }
    }

    private ColorFilter tint(int color) {
        return tints.computeIfAbsent(
                color, c -> new PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN));
    }

    void system(Canvas canvas, Platform system) {
        Bitmap icon = bitmap(context, "systems/" + system.folder);
        box.set(-100, -105, 100, 95);
        paint.setColorFilter(null);
        canvas.drawBitmap(icon, null, box, paint);
    }

    void draw(Canvas c, String name, float x, float y, float size, int color) {
        box.set(x - size / 2, y - size / 2, x + size / 2, y + size / 2);
        paint.setColorFilter(tint(color));
        c.drawBitmap(bitmap(context, "glyphs/" + name), null, box, paint);
    }

    BitmapDrawable drawable(Context context, String name, int color, int size) {
        BitmapDrawable result =
                new BitmapDrawable(context.getResources(), bitmap(context, "glyphs/" + name));
        result.setColorFilter(tint(color));
        result.setBounds(0, 0, size, size);
        return result;
    }
}
