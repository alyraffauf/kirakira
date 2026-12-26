//! Android Keystore integration. Match the preference names and AES-GCM
//! parameters of earlier installs. Keys never leave the Android provider.
use super::*;
use crate::{
    library::prefs::Prefs,
    services::{
        account::{Account, Login},
        net,
    },
};
use base64::{Engine, engine::general_purpose::STANDARD};
use jni::{JValue::Int, objects::JByteArray};
use std::sync::Mutex;

// Serialize key generation so concurrent creates do not overwrite a shared key.
static KEY_LOCK: Mutex<()> = Mutex::new(());

fn lookup_key<'a>(
    env: &mut Env<'a>,
    provider: &JString<'a>,
    alias: &JString<'a>,
) -> Result<JObject<'a>> {
    let store = static_call!(
        env,
        "java/security/KeyStore",
        "getInstance",
        "(Ljava/lang/String;)Ljava/security/KeyStore;",
        obj(provider)
    )?
    .l()?;
    let null = JObject::null();
    call!(
        env,
        &store,
        "load",
        "(Ljava/security/KeyStore$LoadStoreParameter;)V",
        obj(&null)
    )?;
    call!(
        env,
        &store,
        "getKey",
        "(Ljava/lang/String;[C)Ljava/security/Key;",
        obj(alias),
        obj(&null)
    )?
    .l()
}

fn key<'a>(env: &mut Env<'a>, account: Account, create: bool) -> Result<JObject<'a>> {
    let provider = env.new_string("AndroidKeyStore")?;
    let alias = env.new_string(account.alias())?;
    let existing = lookup_key(env, &provider, &alias)?;
    if !existing.is_null() || !create {
        return Ok(existing);
    }
    let _lock = KEY_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let existing = lookup_key(env, &provider, &alias)?;
    if !existing.is_null() {
        return Ok(existing);
    }
    let name = env.new_string("AES")?;
    let generator = static_call!(
        env,
        "javax/crypto/KeyGenerator",
        "getInstance",
        "(Ljava/lang/String;Ljava/lang/String;)Ljavax/crypto/KeyGenerator;",
        obj(&name),
        obj(&provider)
    )?
    .l()?;
    let builder = new!(
        env,
        "android/security/keystore/KeyGenParameterSpec$Builder",
        "(Ljava/lang/String;I)V",
        obj(&alias),
        Int(1 | 2)
    )?;
    let modes = launch::strings(env, &["GCM".into()])?;
    let paddings = launch::strings(env, &["NoPadding".into()])?;
    call!(
        env,
        &builder,
        "setBlockModes",
        "([Ljava/lang/String;)Landroid/security/keystore/KeyGenParameterSpec$Builder;",
        obj(&modes)
    )?;
    call!(
        env,
        &builder,
        "setEncryptionPaddings",
        "([Ljava/lang/String;)Landroid/security/keystore/KeyGenParameterSpec$Builder;",
        obj(&paddings)
    )?;
    let spec = call!(
        env,
        &builder,
        "build",
        "()Landroid/security/keystore/KeyGenParameterSpec;"
    )?
    .l()?;
    call!(
        env,
        &generator,
        "init",
        "(Ljava/security/spec/AlgorithmParameterSpec;)V",
        obj(&spec)
    )?;
    call!(env, &generator, "generateKey", "()Ljavax/crypto/SecretKey;")?.l()
}
fn cipher<'a>(env: &mut Env<'a>) -> Result<JObject<'a>> {
    let transform = env.new_string("AES/GCM/NoPadding")?;
    static_call!(
        env,
        "javax/crypto/Cipher",
        "getInstance",
        "(Ljava/lang/String;)Ljavax/crypto/Cipher;",
        obj(&transform)
    )?
    .l()
}
fn bytes<'a>(env: &mut Env<'a>, data: JObject<'a>) -> Result<Vec<u8>> {
    let raw = env.cast_local::<JByteArray>(data)?;
    env.convert_byte_array(raw)
}
fn finish(env: &mut Env, cipher: &JObject, data: &[u8]) -> Result<Vec<u8>> {
    let input = env.byte_array_from_slice(data)?;
    let output = call!(env, cipher, "doFinal", "([B)[B", obj(&input))?.l()?;
    bytes(env, output)
}
fn encrypt(env: &mut Env, key: &JObject, text: &str) -> Result<(String, String)> {
    let c = cipher(env)?;
    call!(env, &c, "init", "(ILjava/security/Key;)V", Int(1), obj(key))?;
    let iv = call!(env, &c, "getIV", "()[B")?.l()?;
    let iv = bytes(env, iv)?;
    let encrypted = finish(env, &c, text.as_bytes())?;
    Ok((STANDARD.encode(iv), STANDARD.encode(encrypted)))
}
fn decrypt(env: &mut Env, key: &JObject, iv: &str, data: &str) -> net::Result<String> {
    let iv = STANDARD.decode(iv).map_err(|_| net::Error::Credentials)?;
    let data = STANDARD.decode(data).map_err(|_| net::Error::Credentials)?;
    if iv.len() != 12 || data.len() <= 16 || data.len() > 64 * 1024 {
        return Err(net::Error::Credentials);
    }
    let output = maybe(env, |env| {
        let c = cipher(env)?;
        let iv = env.byte_array_from_slice(&iv)?;
        let params = new!(
            env,
            "javax/crypto/spec/GCMParameterSpec",
            "(I[B)V",
            Int(128),
            obj(&iv)
        )?;
        call!(
            env,
            &c,
            "init",
            "(ILjava/security/Key;Ljava/security/spec/AlgorithmParameterSpec;)V",
            Int(2),
            obj(key),
            obj(&params)
        )?;
        finish(env, &c, &data)
    })
    .ok_or(net::Error::Credentials)?;
    String::from_utf8(output).map_err(|_| net::Error::Credentials)
}
pub fn prepare(env: &mut Env, login: &Login) -> net::Result<Prefs> {
    let k = key(env, login.account(), true).map_err(|_| {
        clear(env);
        net::Error::Credentials
    })?;
    login.prepare(|text| maybe(env, |env| encrypt(env, &k, text)).ok_or(net::Error::Credentials))
}
pub fn read(env: &mut Env, ctx: &JObject, account: Account) -> net::Result<Option<Login>> {
    let p =
        maybe(env, |env| system::prefs(env, ctx, account.file())).ok_or(net::Error::Credentials)?;
    let mut current = None;
    account.read(&p, |iv, encrypted| {
        let key = if let Some(key) = &current {
            key
        } else {
            let key = key(env, account, false).map_err(|_| {
                clear(env);
                net::Error::Credentials
            })?;
            if key.is_null() {
                return Err(net::Error::Credentials);
            }
            current.insert(key)
        };
        decrypt(env, key, iv, encrypted)
    })
}
pub fn clear_account(env: &mut Env, ctx: &JObject, account: Account) -> Result<()> {
    let mut p = system::prefs(env, ctx, account.file())?;
    account.clear(&mut p);
    system::write(env, ctx, account.file(), &mut p)
}
