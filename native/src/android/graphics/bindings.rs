//! Canvas and bitmap signatures mirror android.graphics.
#![allow(
    clippy::too_many_arguments,
    reason = "Android specifies the parameter lists"
)]
use jni::bind_java_type;

bind_java_type! {
    pub Bitmap => android.graphics.Bitmap,
    methods {
        fn get_width() -> jint,
        fn get_height() -> jint,
        fn get_allocation_byte_count() -> jint,
        fn set_has_alpha(has_alpha: jboolean),
        fn get_pixels(pixels: [jint], offset: jint, stride: jint, x: jint, y: jint, width: jint, height: jint),
        fn set_pixels(pixels: [jint], offset: jint, stride: jint, x: jint, y: jint, width: jint, height: jint),
        fn extract_alpha() -> Bitmap,
        fn recycle(),
    }
}

bind_java_type! {
    pub BoxF => android.graphics.RectF,
    constructors { fn new() },
    methods { fn set(l: jfloat, t: jfloat, r: jfloat, b: jfloat) }
}
bind_java_type! { pub BoxI => android.graphics.Rect }
bind_java_type! { pub Typeface => android.graphics.Typeface }
bind_java_type! { pub Style => "android.graphics.Paint$Style" }
bind_java_type! { pub Align => "android.graphics.Paint$Align" }
bind_java_type! { pub Cap => "android.graphics.Paint$Cap" }
bind_java_type! { pub Join => "android.graphics.Paint$Join" }
bind_java_type! { pub Dir => "android.graphics.Path$Direction" }
bind_java_type! { pub Tile => "android.graphics.Shader$TileMode" }
bind_java_type! { pub Shader => android.graphics.Shader }

bind_java_type! {
    pub Linear => android.graphics.LinearGradient,
    type_map = { Tile => "android.graphics.Shader$TileMode" },
    constructors {
        fn new(
            x: jfloat,
            y: jfloat,
            x2: jfloat,
            y2: jfloat,
            colors: [jint],
            positions: [jfloat],
            tile: Tile,
        )
    }
}

bind_java_type! {
    pub Radial => android.graphics.RadialGradient,
    type_map = { Tile => "android.graphics.Shader$TileMode" },
    constructors { fn new(x: jfloat, y: jfloat, r: jfloat, colors: [jint], positions: [jfloat], tile: Tile) }
}

bind_java_type! {
    pub Path => android.graphics.Path,
    type_map = { Dir => "android.graphics.Path$Direction" },
    constructors { fn new() },
    methods {
        fn rewind(),
        fn add_round_rect(l: jfloat, t: jfloat, r: jfloat, b: jfloat, rx: jfloat, ry: jfloat, dir: Dir),
        fn move_to(x: jfloat, y: jfloat),
        fn line_to(x: jfloat, y: jfloat),
        fn quad_to(x: jfloat, y: jfloat, u: jfloat, v: jfloat),
        fn cubic_to(x: jfloat, y: jfloat, u: jfloat, v: jfloat, l: jfloat, t: jfloat),
        fn close(),
    }
}

bind_java_type! {
    pub Paint => android.graphics.Paint,
    type_map = {
        Style => "android.graphics.Paint$Style",
        Cap => "android.graphics.Paint$Cap",
        Join => "android.graphics.Paint$Join",
        Align => "android.graphics.Paint$Align",
        Typeface => android.graphics.Typeface,
        Shader => android.graphics.Shader,
    },
    constructors { fn new(flags: jint) },
    methods {
        fn set_color(color: jint),
        fn set_style(style: Style),
        fn set_stroke_cap(cap: Cap),
        fn set_stroke_join(join: Join),
        fn set_stroke_width(width: jfloat),
        fn set_shader(shader: Shader) -> Shader,
        fn set_typeface(face: Typeface) -> Typeface,
        fn set_text_align(align: Align),
        fn set_text_size(size: jfloat),
        fn set_letter_spacing(em: jfloat),
        fn measure_text(s: JString) -> jfloat,
        fn set_alpha(a: jint),
    }
}

bind_java_type! {
    pub Canvas => android.graphics.Canvas,
    type_map = {
        Path => android.graphics.Path,
        BoxF => android.graphics.RectF,
        BoxI => android.graphics.Rect,
        Bitmap => android.graphics.Bitmap,
        Paint => android.graphics.Paint,
    },
    constructors { fn bitmap(target: Bitmap) },
    methods {
        fn save() -> jint,
        fn save_layer_alpha(l: jfloat, t: jfloat, r: jfloat, b: jfloat, alpha: jint) -> jint,
        fn restore(),
        fn translate(x: jfloat, y: jfloat),
        fn scale(sx: jfloat, sy: jfloat),
        fn rotate(angle: jfloat),
        fn clip_path(path: Path) -> jboolean,
        fn clip_rect(l: jfloat, t: jfloat, r: jfloat, b: jfloat) -> jboolean,
        fn draw_rect(l: jfloat, t: jfloat, r: jfloat, b: jfloat, paint: Paint),
        fn draw_round_rect(l: jfloat, t: jfloat, r: jfloat, b: jfloat, rx: jfloat, ry: jfloat, paint: Paint),
        fn draw_path(path: Path, paint: Paint),
        fn draw_line(x: jfloat, y: jfloat, x2: jfloat, y2: jfloat, paint: Paint),
        fn draw_circle(x: jfloat, y: jfloat, r: jfloat, paint: Paint),
        fn draw_points(points: [jfloat], paint: Paint),
        fn draw_text(text: JString, x: jfloat, y: jfloat, paint: Paint),
        fn draw_bitmap(bitmap: Bitmap, src: BoxI, dst: BoxF, paint: Paint),
    }
}
