//! Android instantiates manifest components by name. Keep constructor
//! arguments and fields here, and the actual overrides in the Rust library.
use crate::{A, Class};
use anyhow::{Context, Result, bail, ensure};
use patchit_classfile::descriptor;
use std::fmt::Write;

type Field = (&'static str, &'static str, A);
const HOST: Field = ("host", "I", A::PRIVATE);
const SLOT: Field = ("slot", "I", A::PRIVATE);
const OBJECT: &str = "java/lang/Object";

// The descriptor parser finds the terminating semicolon but does not
// validate the internal class name between L and ;.
fn valid_type(desc: &[u8]) -> bool {
    let dimensions = desc.iter().take_while(|&&b| b == b'[').count();
    if dimensions > 255 {
        return false;
    }
    match &desc[dimensions..] {
        [b'L', name @ .., b';'] => name
            .split(|&b| b == b'/')
            .all(|part| !part.is_empty() && !part.contains(&b'.') && !part.contains(&b'[')),
        _ => true,
    }
}

// Pass the prefix of the constructor arguments to the framework constructor.
// The remaining arguments become immutable fields, in declaration order.
fn class(
    name: &'static str,
    parent: &'static str,
    base: &'static str,
    fields: &[Field],
) -> Result<Class> {
    let mut class = Class::new(name, parent);
    let mut init = base
        .strip_suffix(")V")
        .with_context(|| format!("invalid constructor {parent}{base}"))?
        .to_owned();
    let (params, _) = descriptor::method_types(base.as_bytes())
        .with_context(|| format!("invalid constructor {parent}{base}"))?;
    let mut slot = 1;
    for param in params {
        ensure!(valid_type(param), "invalid constructor {parent}{base}");
        slot += descriptor::type_size(param);
        ensure!(
            slot <= 5,
            "too many invoke-direct registers for {parent}{base}"
        );
    }
    let args = (0..slot)
        .map(|i| format!("p{i}"))
        .collect::<Vec<_>>()
        .join(", ");
    let mut body = format!(".locals 0\ninvoke-direct {{{args}}}, L{parent};-><init>{base}\n");
    for &(field, ty, visibility) in fields {
        let (desc, rest) = descriptor::split_field_type(ty.as_bytes())
            .with_context(|| format!("invalid field {name}.{field}:{ty}"))?;
        ensure!(
            rest.is_empty() && valid_type(desc),
            "invalid field {name}.{field}:{ty}"
        );
        ensure!(
            slot <= 15,
            "iput register p{slot} out of range for {name}.{field}"
        );
        class.add_field(visibility | A::FINAL, field, ty);
        init.push_str(ty);
        let op = match desc[0] {
            b'Z' => "iput-boolean",
            b'B' => "iput-byte",
            b'C' => "iput-char",
            b'S' => "iput-short",
            b'L' | b'[' => "iput-object",
            b'J' | b'D' => "iput-wide",
            b'F' | b'I' => "iput",
            _ => bail!("unsupported adapter field {ty}"),
        };
        writeln!(body, "{op} p{slot}, p0, L{name};->{field}:{ty}")?;
        slot += descriptor::type_size(ty.as_bytes());
    }
    init.push_str(")V");
    body.push_str("return-void");
    class.constructor(base, init, body);
    Ok(class)
}

fn load_library(class: &mut Class) {
    class.initializer(
        r#"
.locals 1
const-string v0, "kirakira"
invoke-static {v0}, Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V
return-void"#,
    );
}

const RETURN_NULL: &str = ".locals 1\nconst/4 v0, 0x0\nreturn-object v0";
const RETURN_ZERO: &str = ".locals 1\nconst/4 v0, 0x0\nreturn v0";
const RETURN_VOID: &str = ".locals 0\nreturn-void";

fn provider(name: &'static str) -> Result<Class> {
    let mut class = class(name, "android/content/ContentProvider", "()V", &[])?;
    load_library(&mut class);
    class.add_method(
        A::PUBLIC,
        "onCreate",
        "()Z",
        ".locals 1\nconst/4 v0, 0x1\nreturn v0",
    );
    // Both providers are read-only.
    class.add_method(
        A::PUBLIC,
        "insert",
        "(Landroid/net/Uri;Landroid/content/ContentValues;)Landroid/net/Uri;",
        RETURN_NULL,
    );
    class.add_method(
        A::PUBLIC,
        "update",
        "(Landroid/net/Uri;Landroid/content/ContentValues;Ljava/lang/String;[Ljava/lang/String;)I",
        RETURN_ZERO,
    );
    class.add_method(
        A::PUBLIC,
        "delete",
        "(Landroid/net/Uri;Ljava/lang/String;[Ljava/lang/String;)I",
        RETURN_ZERO,
    );
    Ok(class)
}

pub fn shared() -> Result<Vec<Class>> {
    let mut header = class(
        "town/aly/kirakira/Header",
        OBJECT,
        "()V",
        &[
            ("width", "I", A::PRIVATE),
            ("height", "I", A::PRIVATE),
            ("flags", "I", A::PRIVATE),
        ],
    )?;
    header.implements(&["android/graphics/ImageDecoder$OnHeaderDecodedListener"]);
    header.add_field(
        A::PRIVATE,
        "info",
        "Landroid/graphics/ImageDecoder$ImageInfo;",
    );
    let mut types = vec![provider("town/aly/kirakira/RomProvider")?, header];
    types.extend(parcelable()?);
    Ok(types)
}

pub fn reader() -> Result<Class> {
    let mut reader = class(
        "town/aly/kirakira/check/Reader",
        "android/app/Instrumentation",
        "()V",
        &[],
    )?;
    reader.add_field(A::PRIVATE, "screen", "Ljava/lang/String;");
    load_library(&mut reader);
    Ok(reader)
}

fn activities() -> Result<Vec<Class>> {
    let mut host = class(
        "town/aly/kirakira/Host",
        "android/app/Activity",
        "()V",
        &[("role", "I", A::PRIVATE)],
    )?;
    host.make_abstract();
    host.add_field(A::PRIVATE, "host", "I");
    load_library(&mut host);
    let mut classes = vec![host];
    for (name, role) in [
        ("town/aly/kirakira/Home", 0),
        ("town/aly/kirakira/Companion", 1),
        ("town/aly/kirakira/SecondaryHome", 2),
        ("town/aly/kirakira/Companion$ReturnFocus", 3),
    ] {
        let parent = "town/aly/kirakira/Host";
        let mut activity = Class::new(name, parent);
        activity.constructor(
            "(I)V", "()V",
            format!(".locals 1\nconst/16 v0, 0x{role:x}\ninvoke-direct {{p0, v0}}, L{parent};-><init>(I)V\nreturn-void"),
        );
        classes.push(activity);
    }
    Ok(classes)
}

fn views() -> Result<[Class; 6]> {
    let board = class(
        "town/aly/kirakira/Board",
        "android/view/View",
        "(Landroid/content/Context;)V",
        &[
            HOST,
            SLOT,
            (
                "access",
                "Landroid/view/accessibility/AccessibilityNodeProvider;",
                A::PRIVATE,
            ),
        ],
    )?;
    let overlay = class(
        "town/aly/kirakira/Overlay",
        "android/view/View",
        "(Landroid/content/Context;)V",
        &[HOST, SLOT],
    )?;
    let access = class(
        "town/aly/kirakira/Access",
        "android/view/accessibility/AccessibilityNodeProvider",
        "()V",
        &[HOST, SLOT],
    )?;
    let screen = class(
        "town/aly/kirakira/Screen",
        "android/app/Presentation",
        "(Landroid/content/Context;Landroid/view/Display;I)V",
        &[HOST],
    )?;
    let mut editor = class(
        "town/aly/kirakira/Editor",
        "android/widget/EditText",
        "(Landroid/content/Context;)V",
        &[HOST],
    )?;
    editor.implements(&[
        "android/text/TextWatcher",
        "android/widget/TextView$OnEditorActionListener",
    ]);
    for method in ["beforeTextChanged", "onTextChanged"] {
        editor.add_method(
            A::PUBLIC,
            method,
            "(Ljava/lang/CharSequence;III)V",
            RETURN_VOID,
        );
    }
    let mut snap = class(
        "town/aly/kirakira/Snap",
        "android/view/ViewOutlineProvider",
        "()V",
        &[
            HOST,
            ("token", "J", A::PRIVATE),
            ("radius", "F", A::PRIVATE),
        ],
    )?;
    snap.implements(&[
        "android/view/TextureView$SurfaceTextureListener",
        "android/media/MediaPlayer$OnInfoListener",
        "android/media/MediaPlayer$OnErrorListener",
        "android/media/MediaPlayer$OnVideoSizeChangedListener",
    ]);
    snap.add_method(
        A::PUBLIC,
        "onSurfaceTextureUpdated",
        "(Landroid/graphics/SurfaceTexture;)V",
        RETURN_VOID,
    );
    Ok([board, overlay, access, screen, editor, snap])
}

fn listeners() -> Result<[Class; 7]> {
    let mut job = class(
        "town/aly/kirakira/Job",
        OBJECT,
        "()V",
        &[("id", "J", A::PRIVATE)],
    )?;
    job.implements(&["java/lang/Runnable"]);
    let mut displays = class("town/aly/kirakira/Displays", OBJECT, "()V", &[HOST])?;
    displays.implements(&["android/hardware/display/DisplayManager$DisplayListener"]);
    let mut audio = class(
        "town/aly/kirakira/AudioEvents",
        "android/media/AudioManager$AudioPlaybackCallback",
        "()V",
        &[HOST],
    )?;
    audio.implements(&["android/media/AudioManager$OnAudioFocusChangeListener"]);
    Ok([
        job,
        displays,
        audio,
        class(
            "town/aly/kirakira/Packages",
            "android/content/pm/LauncherApps$Callback",
            "()V",
            &[HOST],
        )?,
        class(
            "town/aly/kirakira/Brightness",
            "android/database/ContentObserver",
            "(Landroid/os/Handler;)V",
            &[HOST],
        )?,
        class(
            "town/aly/kirakira/Connectivity",
            "android/net/ConnectivityManager$NetworkCallback",
            "()V",
            &[HOST],
        )?,
        class(
            "town/aly/kirakira/Receiver",
            "android/content/BroadcastReceiver",
            "()V",
            &[HOST],
        )?,
    ])
}

fn shizuku() -> Result<[Class; 2]> {
    let mut service = provider("town/aly/kirakira/ShizukuProvider")?;
    service.add_method(
        A::PUBLIC,
        "query",
        concat!(
            "(Landroid/net/Uri;[Ljava/lang/String;Ljava/lang/String;",
            "[Ljava/lang/String;Ljava/lang/String;)Landroid/database/Cursor;"
        ),
        RETURN_NULL,
    );
    service.add_method(
        A::PUBLIC,
        "getType",
        "(Landroid/net/Uri;)Ljava/lang/String;",
        RETURN_NULL,
    );
    let grant = class("town/aly/kirakira/Grant", "android/os/Binder", "()V", &[])?;

    Ok([service, grant])
}

// Typed Parcel reads can look up the enclosing class of a cached CREATOR.
// Preserve the nested class relationship as well as the wire type name.
fn parcelable() -> Result<[Class; 2]> {
    let nested = "moe/shizuku/api/BinderContainer$Creator";
    let mut creator = class(nested, OBJECT, "()V", &[])?;
    creator.make_final();
    creator.implements(&["android/os/Parcelable$Creator"]);
    let name = "moe/shizuku/api/BinderContainer";
    let mut container = class(
        name,
        OBJECT,
        "()V",
        &[("binder", "Landroid/os/IBinder;", A::PUBLIC)],
    )?;
    container.static_member(&mut creator)?;
    container.implements(&["android/os/Parcelable"]);
    container.add_method(A::PUBLIC, "describeContents", "()I", RETURN_ZERO);
    let ty = "Landroid/os/Parcelable$Creator;";
    container.add_field(A::PUBLIC | A::STATIC | A::FINAL, "CREATOR", ty);
    container.initializer(format!(
        ".locals 1
new-instance v0, L{nested};
invoke-direct {{v0}}, L{nested};-><init>()V
sput-object v0, L{name};->CREATOR:{ty}
return-void"
    ));
    Ok([creator, container])
}

// app_process runs outside the app's class loader. Select the ABI of that
// process, then load the uncompressed native library straight from the APK.
fn task_helper() -> Class {
    let mut helper = Class::new("town/aly/kirakira/TaskSnapshotHelper", OBJECT);
    helper.initializer(
        r#"
.locals 3
const-string v0, "java.class.path"
invoke-static {v0}, Ljava/lang/System;->getProperty(Ljava/lang/String;)Ljava/lang/String;
move-result-object v0
const-string v1, "!/lib/"
invoke-virtual {v0, v1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
move-result-object v0
invoke-static {}, Landroid/os/Process;->is64Bit()Z
move-result v1
if-eqz v1, :narrow
sget-object v1, Landroid/os/Build;->SUPPORTED_64_BIT_ABIS:[Ljava/lang/String;
goto :selected
:narrow
sget-object v1, Landroid/os/Build;->SUPPORTED_32_BIT_ABIS:[Ljava/lang/String;
:selected
const/4 v2, 0x0
aget-object v1, v1, v2
invoke-virtual {v0, v1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
move-result-object v0
const-string v1, "/libkirakira.so"
invoke-virtual {v0, v1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
move-result-object v0
invoke-static {v0}, Ljava/lang/System;->load(Ljava/lang/String;)V
return-void"#,
    );
    helper
}

pub fn launcher() -> Result<Vec<Class>> {
    let mut classes = activities()?;
    classes.extend(views()?);
    classes.extend(listeners()?);
    classes.extend(shizuku()?);
    classes.push(task_helper());
    Ok(classes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn narrow_fields_use_typed_stores() -> Result<()> {
        let fields = ["Z", "B", "C", "S"].map(|ty| (ty, ty, A::PRIVATE));
        let source = class("Fields", OBJECT, "()V", &fields)?.render()?;
        for (i, op) in ["boolean", "byte", "char", "short"].iter().enumerate() {
            assert!(source.contains(&format!("iput-{op} p{}, p0,", i + 1)));
        }
        Ok(())
    }

    #[test]
    fn reject_bad_descriptors_and_unencodable_registers() {
        for base in [
            "",
            "(I)",
            "()I",
            "(V)V",
            "(L;)V",
            "([Lfoo//bar;)V",
            "(JJZ)V",
        ] {
            assert!(class("Bad", OBJECT, base, &[]).is_err(), "{base}");
        }
        for ty in ["", "V", "II", "[", "L;", "[L;", "Lfoo.bar;", "LObject", "Q"] {
            assert!(
                class("Bad", OBJECT, "()V", &[("bad", ty, A::PRIVATE)]).is_err(),
                "{ty}"
            );
        }
        assert!(class("Good", OBJECT, "()V", &[("url", "Lpkg/URL;", A::PRIVATE)]).is_ok());
        assert!(class("Bad", OBJECT, "()V", &[HOST; 16]).is_err());
    }
}
