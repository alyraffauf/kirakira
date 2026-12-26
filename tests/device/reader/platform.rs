//! Only test with synthetic records and only under the instrumentation UID.
use super::*;
use crate::services::{
    account::{Account, Login},
    net::Cancel,
    scraper::Service,
};

pub fn run(env: &mut Env, reader: &JObject) -> Check<()> {
    let ctx = call!(env, reader, "getContext", "()Landroid/content/Context;")?.l()?;
    ensure!(
        app_id(env, &ctx)? == "town.aly.kirakira.check",
        "Expected a disposable test package"
    );
    rom_provider(env, &ctx)?;
    parcelable(env)?;
    let profiles: [(_, &[&str]); 3] = [
        (Account::SteamGrid, &["sample-art-key"]),
        (
            Account::ScreenScraper,
            &["demo", "sample-user-pw", "test-dev", "sample-dev-pw"],
        ),
        (Account::Retro, &["demo-player", "sample-web-key"]),
    ];
    for (a, fields) in profiles {
        let login = Login::from_fields(a, fields).context("Missing test profile")?;
        let mut data = keystore::prepare(env, &login)
            .map_err(|_| anyhow::anyhow!("AndroidKeyStore encryption failed for {a:?}"))?;
        ensure!(!data.strings("").any(|s| s.starts_with("sample-")));
        system::write(env, &ctx, a.file(), &mut data)?;
    }
    // Read after all three writes. Both artwork providers share a file.
    for (a, _) in profiles {
        let restored = keystore::read(env, &ctx, a)
            .ok()
            .flatten()
            .context("Failed to reload profile")?;
        let same = match restored {
            Login::Steam(k) => a == Account::SteamGrid && k == "sample-art-key",
            Login::Screen(s) => {
                a == Account::ScreenScraper
                    && s.user == "demo"
                    && s.developer == "test-dev"
                    && s.password == "sample-user-pw"
                    && s.dev_password == "sample-dev-pw"
            }
            Login::Retro(r) => {
                a == Account::Retro && r.user == "demo-player" && r.key == "sample-web-key"
            }
        };
        ensure!(same, "Restored profile differed for {a:?}");
        keystore::clear_account(env, &ctx, a)?;
        ensure!(matches!(keystore::read(env, &ctx, a), Ok(None)));
    }
    let mut bytes = Vec::new();
    let mut encoder = png::Encoder::new(&mut bytes, 2, 1);
    encoder.set_color(png::ColorType::Rgb);
    encoder
        .write_header()?
        .write_image_data(&[254, 245, 239, 82, 68, 94])?;
    let mut service = http::Http::new(env, "test", Cancel::default());
    ensure!(
        service.decoded_mime(&bytes).as_deref() == Some("image/png"),
        "Valid PNG rejected"
    );
    ensure!(
        service.decoded_mime(&bytes[..18]).is_none(),
        "Broken PNG accepted"
    );
    Ok(())
}

/// Exercise the production Android provider and JNI entry point in this
/// test app's private directory without granting access to a real library.
fn rom_provider(env: &mut Env, ctx: &JObject) -> Check<()> {
    let files = system::storage(env, ctx)?.private;
    let games = files.join("sample");
    let name = "Étoile 100% #1.gba";
    let game = games.join(name);
    let contents = b"Example";
    let mut prefs = system::prefs(env, ctx, "kirakira")?;
    let previous = prefs
        .has("romRoot")
        .then(|| prefs.string("romRoot").to_owned());
    std::fs::create_dir_all(&games)?;
    let result = (|| -> Check<()> {
        std::fs::write(&game, contents)?;
        prefs.set("romRoot", games.to_string_lossy().as_ref());
        system::write(env, ctx, "kirakira", &mut prefs)?;
        check_rom(env, ctx, &game, name, contents)
    })();
    if result.is_err() {
        clear(env);
    }
    prefs.set("romRoot", previous);
    let restore = system::write(env, ctx, "kirakira", &mut prefs);
    let remove = std::fs::remove_file(&game);
    result?;
    restore?;
    remove?;
    Ok(())
}

fn check_rom(
    env: &mut Env,
    ctx: &JObject,
    game: &std::path::Path,
    name: &str,
    contents: &[u8],
) -> Check<()> {
    let resolver = call!(
        env,
        ctx,
        "getContentResolver",
        "()Landroid/content/ContentResolver;"
    )?
    .l()?;
    let uri = launch::uri(
        env,
        &format!(
            "content://town.aly.kirakira.check.rom{}",
            crate::players::intent::path(&game.to_string_lossy())
        ),
    )?;
    let columns = launch::strings(
        env,
        &["_size".into(), "unknown".into(), "_display_name".into()],
    )?;
    let nil = JObject::null();
    let row = call!(
        env, &resolver, "query",
        "(Landroid/net/Uri;[Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;)Landroid/database/Cursor;",
        obj(&uri), obj(&columns), obj(&nil), obj(&nil), obj(&nil)
    )?.l()?;
    io::use_stream(env, &row, |env| {
        ensure!(call!(env, &row, "moveToFirst", "()Z")?.z()?);
        ensure!(call!(env, &row, "getColumnCount", "()I")?.i()? == 2);
        let size = call!(env, &row, "getLong", "(I)J", Int(0))?.j()?;
        let label = call!(env, &row, "getString", "(I)Ljava/lang/String;", Int(1))?.l()?;
        ensure!(size == contents.len() as i64 && string(env, label)? == name);
        Ok(())
    })?;
    let stream = call!(
        env,
        &resolver,
        "openInputStream",
        "(Landroid/net/Uri;)Ljava/io/InputStream;",
        obj(&uri)
    )?
    .l()?;
    io::use_stream(env, &stream, |env| {
        for &byte in contents {
            ensure!(call!(env, &stream, "read", "()I")?.i()? == i32::from(byte));
        }
        ensure!(call!(env, &stream, "read", "()I")?.i()? == -1);
        Ok(())
    })?;
    let mode = env.new_string("w")?;
    let rejected = call!(
        env,
        &resolver,
        "openFileDescriptor",
        "(Landroid/net/Uri;Ljava/lang/String;)Landroid/os/ParcelFileDescriptor;",
        obj(&uri),
        obj(&mode)
    );
    if let Ok(descriptor) = rejected {
        io::close(env, &descriptor.l()?)?;
        bail!("Read-only provider opened a writable file");
    }
    let thrown = env.exception_occurred();
    env.exception_clear();
    let thrown = thrown.context("No exception for a write request")?;
    ensure!(env.is_instance_of(&thrown, jni::jni_str!("java/io/FileNotFoundException"))?);
    ensure!(std::fs::read(game)? == contents);
    Ok(())
}

/// Use a local binder. No Shizuku service, permissions or remote calls.
fn parcelable(env: &mut Env) -> Check<()> {
    let binder = new!(env, "android/os/Binder", "()V")?;
    let item = new!(
        env,
        "moe/shizuku/api/BinderContainer",
        "(Landroid/os/IBinder;)V",
        obj(&binder)
    )?;
    let class = env.get_object_class(&item)?;
    let loader = call!(env, &class, "getClassLoader", "()Ljava/lang/ClassLoader;")?.l()?;
    let creator = constant!(
        env,
        "moe/shizuku/api/BinderContainer",
        "CREATOR",
        "Landroid/os/Parcelable$Creator;"
    )?
    .l()?;
    let kind = env.get_object_class(&creator)?;
    let enclosing = call!(env, &kind, "getEnclosingClass", "()Ljava/lang/Class;")?.l()?;
    ensure!(
        env.is_same_object(&class, &enclosing)?,
        "Wrong Parcelable creator class"
    );
    let array = call!(env, &creator, "newArray", "(I)[Ljava/lang/Object;", Int(2))?.l()?;
    ensure!(env.is_instance_of(&array, jni::jni_str!("[Lmoe/shizuku/api/BinderContainer;"))?);

    // Android caches the creator after the first read.
    for _ in 0..2 {
        let parcel =
            static_call!(env, "android/os/Parcel", "obtain", "()Landroid/os/Parcel;")?.l()?;
        call!(
            env,
            &parcel,
            "writeParcelable",
            "(Landroid/os/Parcelable;I)V",
            obj(&item),
            Int(0)
        )?;
        call!(env, &parcel, "setDataPosition", "(I)V", Int(0))?;
        let copy = call!(
            env,
            &parcel,
            "readParcelable",
            "(Ljava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Object;",
            obj(&loader),
            obj(&class)
        )?
        .l()?;
        call!(env, &parcel, "recycle", "()V")?;
        let restored = field!(env, &copy, "binder", "Landroid/os/IBinder;")?.l()?;
        ensure!(
            env.is_same_object(&binder, &restored)?,
            "Binder identity changed"
        );
    }
    Ok(())
}
