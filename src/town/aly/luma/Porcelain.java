package town.aly.luma;

import static android.graphics.Shader.TileMode.CLAMP;

import android.graphics.*;

/** Build the two backgrounds and the tile materials once, off the animation thread. */
final class Porcelain {
    private final Palette colors;

    Porcelain(Palette colors) {
        this.colors = colors;
    }

    private static final int WHITE = 0xffffffff;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();

    private Paint color(int value) {
        p.setShader(null);
        p.setColor(value);
        p.setStyle(Paint.Style.FILL);
        return p;
    }

    private Paint stroke(int value, float width) {
        color(value).setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        return p;
    }

    private void wash(Canvas c, float x, float y, float radius, int tint) {
        color(WHITE).setShader(new RadialGradient(x, y, radius, tint, tint & 0xffffff, CLAMP));
        c.drawCircle(x, y, radius, p);
    }

    private Paint ramp(float w, float h, int... colors) {
        color(WHITE).setShader(new LinearGradient(0, 0, w, h, colors, null, CLAMP));
        return p;
    }

    Bitmap backdrop(int w, int h, boolean top) {
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        c.scale(w / 1920f, h / 1080f);
        if (colors.dark) {
            c.drawPaint(ramp(0, 1080, 0xff101521, 0xff141a28, 0xff0c101a, 0xff090c13));
            wash(c, 55, 245, 1000, 0x49276b85);
            wash(c, 1740, 675, 945, 0x403f3c95);
            wash(c, 490, 1040, 787, 0x25285d69);
        } else {
            c.drawPaint(ramp(0, 1080, 0xfffafcfe, 0xffe4e8ef, 0xffdbe0e9, 0xffeff3f8));
            wash(c, 160, 170, 909, 0x54a5e9ff);
            wash(c, 1740, 740, 900, 0x47c4b3ff);
            wash(c, 1330, 100, 680, 0x52fff7e2);
            wash(c, 390, 1060, 700, 0x449ef9e4);
        }
        if (top) {
            // Echo the staggered rows on the top LCD, with a light fade under the status line.
            for (int i = -1; i < 6; i++) {
                for (int j = -1; j < 10; j++) {
                    float x = j * 239 + (i % 2 == 0 ? 0 : 115) - 30, y = i * 225 - 55;
                    r.set(x, y, x + 204, y + 199);
                    c.drawRoundRect(r, 45, 45, color(colors.color(0x61ffffff, 0x0cffffff)));
                    r.inset(15, 15);
                    c.drawRoundRect(r, 31, 31, color(colors.color(0x27b0bdd2, 0x32080e1c)));
                }
            }
            if (colors.dark) {
                c.drawPaint(
                        ramp(0, 1080, 0xdd0d111b, 0x130c121b, 0x000c111b, 0x600b0d19, 0xee0c1019));
                wash(c, 950, 876, 770, 0x9f0c101b);
            } else {
                c.drawPaint(
                        ramp(0, 1080, 0xebffffff, 0x35ffffff, 0x00ffffff, 0x20f6f8ff, 0xafedf2fa));
                wash(c, 950, 876, 770, 0xd9f3f7fc);
            }
        } else if (!colors.dark) {
            wash(c, 1030, 330, 866, 0x99ffffff);
            c.drawPaint(ramp(0, 1080, 0x35ffffff, 0x00ffffff, 0x00ffffff, 0x05ffffff, 0x90faffff));
        }
        bitmap.setHasAlpha(false);
        bitmap.prepareToDraw();
        return bitmap;
    }

    // The draw area is 320px square inside a 400px bitmap, leaving space for penumbra.
    Bitmap halo() {
        Bitmap b = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        color(0xff26d9c4).setShadowLayer(51, 0, 21, colors.color(0x9913aca4, 0xb00bdfc5));
        c.drawRoundRect(85, 85, 395, 395, 67, 67, p);
        p.clearShadowLayer();
        b.prepareToDraw();
        return b;
    }

    Bitmap glass(boolean active) {
        Bitmap b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        r.set(40, 40, 360, 360);
        color(colors.color(0x88ffffff, 0xe01c2535))
                .setShadowLayer(22, 0, 13, colors.color(0x40304357, 0x9303060e));
        c.drawRoundRect(r, 69, 69, p);
        p.clearShadowLayer();
        if (active) {
            if (colors.dark) ramp(104, 360, 0xff498794, 0xff27515e, 0xff18645e, 0xff289a88);
            else ramp(104, 360, 0xfff3fffe, 0xffd7fff8, 0xff94f5de, 0xffa4ffed);
        } else if (colors.dark) ramp(245, 371, 0xff485367, 0xfa303a4d, 0xf9242b3b, 0xf82c3246);
        else ramp(330, 370, 0xffffffff, 0xc9ffffff, 0x55f4f8ff, 0xddffffff);
        c.drawRoundRect(r, 69, 69, p);
        p.setShader(
                new LinearGradient(
                        44,
                        39,
                        184,
                        375,
                        colors.dark
                                ? new int[] {
                                    0x79e2efff, 0x318da3b1, 0x10b7bad4, 0x2195a4b7, 0x4aaee3ff
                                }
                                : new int[] {
                                    0xffffffff, 0xeeffffff, 0x88afc0d4, 0x77c6d2e9, 0xfaffffff
                                },
                        null,
                        CLAMP));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5);
        c.drawRoundRect(r, 69, 69, p);
        r.inset(5, 5);
        p.setShader(
                new LinearGradient(
                        40, 60, 310, 350, colors.color(0xefffffff, 0x30ffffff), 0x1bffffff, CLAMP));
        p.setStrokeWidth(3);
        c.drawRoundRect(r, 65, 65, p);
        b.prepareToDraw();
        return b;
    }

    /** Color marks are drawn at 2x. Their short labels stay legible on a six-column grid. */
    Bitmap system(Studio studio, Entry e, Bitmap cover) {
        Bitmap b = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        String label =
                e.system != null && e.title.equals(e.system.title) ? e.system.label : e.title;
        c.save();
        c.translate(160, 126);
        if (cover != null) {
            path.rewind();
            path.addRoundRect(-89, -83, 89, 84, 36, 36, Path.Direction.CW);
            c.clipPath(path);
            studio.bitmap(c, cover, -89, -83, 89, 84, true);
        } else
            switch (e.key) {
                case "n3ds" -> {
                    c.rotate(-10);
                    c.drawRoundRect(-91, -61, 43, 47, 22, 22, ramp(50, 90, 0xffffa6a4, 0xfffa5b78));
                    c.rotate(16);
                    c.drawRoundRect(-48, -47, 92, 66, 23, 23, ramp(6, 74, 0xfffe4863, 0xffeb1345));
                    c.drawRoundRect(-48, -47, 92, 66, 23, 23, stroke(0xddffffff, 5));
                    c.drawRoundRect(-23, -21, 67, 40, 10, 10, color(0xfffcf6fa));
                }
                case "nds" -> {
                    for (int y : new int[] {-74, 6}) {
                        c.drawRoundRect(
                                -69,
                                y,
                                69,
                                y + 69,
                                15,
                                15,
                                ramp(
                                        10,
                                        84,
                                        colors.color(0xff369bff, 0xff6ad5ff),
                                        colors.color(0xff176af4, 0xff399fff)));
                        c.drawRoundRect(
                                -55,
                                y + 13,
                                55,
                                y + 56,
                                5,
                                5,
                                color(colors.color(0xfff4fbff, 0xff2a374f)));
                    }
                }
                case "gba" -> {
                    for (int x : new int[] {-88, -12}) {
                        path.rewind();
                        path.moveTo(x, -53);
                        path.quadTo(x, -86, x + 27, -65);
                        path.lineTo(x + 95, -15);
                        path.quadTo(x + 115, 0, x + 95, 15);
                        path.lineTo(x + 27, 65);
                        path.quadTo(x, 86, x, 53);
                        path.close();
                        c.drawPath(
                                path,
                                ramp(
                                        81,
                                        50,
                                        colors.color(0xcc9560fd, 0xffcfadff),
                                        colors.color(0xed5b48db, 0xe89576ff)));
                    }
                }
                case "gbc" -> {
                    for (int i = 0; i < 6; i++) {
                        c.drawOval(
                                -32,
                                -82,
                                32,
                                9,
                                color(
                                        new int[] {
                                                    0xeafb526c,
                                                    0xeaff952c,
                                                    0xeaffce15,
                                                    0xea19cb81,
                                                    0xea12abf4,
                                                    0xeaa466fb
                                                }
                                                [i]));
                        c.rotate(60);
                    }
                    c.drawCircle(0, 0, 20, color(0xfffdfdff));
                }
                case "gb" -> {
                    Paint green = ramp(25, 82, 0xff78cc33, 0xff35aa4d);
                    c.drawRoundRect(-74, -26, 74, 26, 12, 12, green);
                    c.drawRoundRect(-26, -74, 26, 74, 12, 12, green);
                    c.drawCircle(0, 0, 11, color(0xddffffff));
                }
                case "n64" -> {
                    p.setStrokeCap(Paint.Cap.ROUND);
                    p.setStrokeWidth(46);
                    color(0xff1ba976).setStyle(Paint.Style.STROKE);
                    c.drawLine(-54, 53, -54, -54, p);
                    color(0xff437bfa).setStyle(Paint.Style.STROKE);
                    c.drawLine(54, 54, 54, -53, p);
                    color(0xffffb634).setStyle(Paint.Style.STROKE);
                    c.drawLine(-54, -54, 54, 54, p);
                    c.drawCircle(54, 54, 23, color(0xfffa474a));
                }
                case "snes" -> {
                    for (int tint : new int[] {0xff3384fb, 0xfffb4754, 0xffffb40b, 0xff17bc74}) {
                        c.drawCircle(0, -53, 35, color(tint));
                        c.rotate(90);
                    }
                }
                case "nes" -> {
                    c.drawRoundRect(-95, -37, 95, 37, 37, 37, color(0xfffc4346));
                    c.drawCircle(-51, 0, 23, color(WHITE));
                    c.drawCircle(51, 0, 23, color(WHITE));
                }
                default -> studio.glyphs.draw(c, "folder-open-fill", 0, 0, 166, 0xff329aff);
            }
        c.restore();
        studio.fit(c, label, 160, 267, 51, 278, colors.ink, Paint.Align.CENTER);
        b.prepareToDraw();
        return b;
    }
}
