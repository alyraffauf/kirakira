//! Android Storage Access Framework. Work involving a content provider, audio
//! decoder or file transfer stays off the input thread. Only the resulting
//! values are installed into the live launcher.
use crate::android::{
    jobs::Queue,
    runtime::{PREFS, Runtime},
    *,
};
use crate::{
    audio::track,
    launcher::panels::{Command, Document, Sheet, documents},
    library::prefs::{self, Prefs},
    library::storage,
    library::{
        browser::Browser,
        media::{self, Custom},
    },
    ui::Density,
};
use anyhow::{Result as Transfer, ensure};
use jni::objects::Reference;
use std::{
    path::{Path, PathBuf},
    sync::{Arc, OnceLock},
};

// A replacement Home must queue behind an import still finishing for its
// predecessor. Otherwise pruning can delete the other job's unpublished file.
fn document_queue(env: &mut Env) -> Result<&'static Queue> {
    static QUEUE: OnceLock<Queue> = OnceLock::new();
    if let Some(queue) = QUEUE.get() {
        return Ok(queue);
    }
    let worker = Queue::worker(env, 1)?;
    Ok(QUEUE.get_or_init(|| worker))
}

enum Picked {
    Folder(Document, PathBuf),
    Media(serde_json::Map<String, serde_json::Value>, Updated),
    Backup(prefs::Backup),
    Exported,
}
enum Updated {
    GameArt(String, [Option<PathBuf>; 2]),
    Wallpapers([Option<PathBuf>; 2]),
    Music(String),
}

enum Edit {
    Set(Custom, String),
    Remove(Custom, Option<Custom>),
    Music(Option<track::Track>),
}

impl Edit {
    // Imports, resets and orphan cleanup share a serial worker. Read the
    // latest preferences here so a queued reset sees any preceding import.
    fn save(self, env: &mut Env, context: &JObject, private: &Path) -> Transfer<Picked> {
        let mut prefs = system::prefs(env, context, PREFS)?;
        let update = match self {
            Self::Set(art, path) => {
                prefs.set(art.key(), path);
                Self::art_update(&art, &prefs, private)
            }
            Self::Remove(art, other) => {
                art.clear(&mut prefs);
                if let Some(other) = other {
                    other.clear(&mut prefs);
                }
                Self::art_update(&art, &prefs, private)
            }
            Self::Music(Some(track)) => {
                let title = format!("Home music: {}", track.label);
                track.install(&mut prefs);
                Updated::Music(title)
            }
            Self::Music(None) => {
                track::clear(&mut prefs);
                Updated::Music("Using theme music.".into())
            }
        };
        let changes = prefs.changes();
        system::commit(env, context, PREFS, &mut prefs)?;
        if matches!(update, Updated::Music(_)) {
            track::prune(&prefs, private);
        } else {
            media::prune_custom(&prefs, private);
        }
        Ok(Picked::Media(changes, update))
    }
    fn art_update(art: &Custom, prefs: &Prefs, private: &Path) -> Updated {
        match art {
            Custom::Wallpaper { .. } => Updated::Wallpapers(media::wallpapers(prefs, private)),
            Custom::Cover(key) | Custom::Hero(key) => {
                Updated::GameArt(key.clone(), media::game_art(key, prefs, private))
            }
        }
    }
}

fn prepare(env: &mut Env, path: &Path) -> bool {
    maybe(env, |env| {
        let player = new!(env, "android/media/MediaPlayer", "()V")?;
        let valid = maybe(env, |env| {
            let path = env.new_string(path.to_string_lossy())?;
            call!(
                env,
                &player,
                "setDataSource",
                "(Ljava/lang/String;)V",
                obj(&path)
            )?;
            call!(env, &player, "prepare", "()V")?;
            Ok(())
        })
        .is_some();
        call!(env, &player, "release", "()V")?;
        Ok(valid)
    })
    .unwrap_or(false)
}
fn transfer(
    env: &mut Env,
    context: &JObject,
    doc: Document,
    uri: &JObject,
    private: &Path,
    snapshot: Option<Prefs>,
) -> Transfer<Picked> {
    let resolver = hardware::resolver(env, context)?;
    let scheme = call!(env, uri, "getScheme", "()Ljava/lang/String;")?.l()?;
    ensure!(string(env, scheme)? == "content", "Not a document");
    match doc {
        Document::Root | Document::Extra | Document::Screenshots => {
            let volumes = system::storage(env, context)?;
            let path = io::path(env, uri, &volumes, true)?
                .ok_or_else(|| anyhow::anyhow!("No matching storage volume"))?;
            Ok(Picked::Folder(doc, path))
        }
        Document::Track => {
            let name = io::name(env, &resolver, uri);
            let path = maybe(env, |env| {
                let volumes = system::storage(env, context)?;
                io::path(env, uri, &volumes, false)
            })
            .flatten();
            let stream = call!(
                env,
                &resolver,
                "openInputStream",
                "(Landroid/net/Uri;)Ljava/io/InputStream;",
                obj(uri)
            )?
            .l()?;
            let bytes = io::read(env, &stream, track::LIMIT)?;
            let track = track::Track::save(private, &name, path.as_deref(), &bytes, |tmp| {
                prepare(env, tmp)
            })?;
            Edit::Music(Some(track)).save(env, context, private)
        }
        Document::Image(art) => {
            let path = bitmap::import(env, &resolver, uri, &art, private)?;
            Edit::Set(art, path).save(env, context, private)
        }
        Document::Import => {
            let input = call!(
                env,
                &resolver,
                "openInputStream",
                "(Landroid/net/Uri;)Ljava/io/InputStream;",
                obj(uri)
            )?
            .l()?;
            let bytes = io::read(env, &input, prefs::MAX_BACKUP_BYTES)?;
            Ok(Picked::Backup(prefs::decode_backup(&bytes)?))
        }
        Document::Export => {
            let bytes = snapshot
                .ok_or_else(|| anyhow::anyhow!("Missing settings"))?
                .export()?;
            let mode = env.new_string("wt")?;
            let out = call!(
                env,
                &resolver,
                "openOutputStream",
                "(Landroid/net/Uri;Ljava/lang/String;)Ljava/io/OutputStream;",
                obj(uri),
                obj(&mode)
            )?
            .l()?;
            io::write(env, &out, &bytes)?;
            Ok(Picked::Exported)
        }
    }
}
impl Runtime {
    pub fn request_access(&mut self) {
        let mut prompt = Sheet::prompt(
            "Open your library",
            "Allow file access to read your games and ES-DE artwork. KiraKira keeps your favorites and play history separately.",
            "Allow file access",
            Command::GrantAccess,
        );
        prompt.options[1].name = "Later".into();
        self.sheets.push(&mut self.h, prompt);
    }
    pub fn document(&mut self, env: &mut Env, doc: Document) -> Result<()> {
        let code = doc.code();
        if self.external(env, &doc.intent(), Some(code))? {
            self.pending_art = match doc {
                Document::Image(Custom::Cover(k) | Custom::Hero(k)) => Some(k),
                _ => None,
            };
        } else {
            self.message(env, "No picker is available on this device.")?;
        }
        self.changed(env)
    }
    pub fn result(&mut self, env: &mut Env, request: i32, code: i32, data: &JObject) -> Result<()> {
        let key = matches!(request, 1006 | 1007)
            .then(|| self.pending_art.take())
            .flatten();
        let Some(doc) = Document::request(request, key) else {
            return self.changed(env);
        };
        if code != -1 || data.is_null() {
            return self.changed(env);
        }
        let uri = call!(env, data, "getData", "()Landroid/net/Uri;")?.l()?;
        if uri.is_null() {
            return self.changed(env);
        }
        let uri = env.new_global_ref(uri)?;
        let id = self.id;
        let main = self.main.clone();
        let ctx = self.context.clone();
        let snapshot = if doc == Document::Export {
            self.h.b.save_shelf(&mut self.h.prefs);
            Some(self.h.prefs.clone())
        } else {
            None
        };
        let private = self.h.storage.private.clone();
        document_queue(env)?.post(env, move |env| {
            let fail = match &doc {
                Document::Root | Document::Extra => {
                    "Choose a local ROM folder on internal storage or an SD card."
                }
                Document::Screenshots => "Could not resolve that folder. Enter its path manually.",
                Document::Image(_) => "Could not read that image.",
                Document::Track => "Choose a playable audio file smaller than 24 MB.",
                Document::Import => "Could not read the backup. Your settings are unchanged.",
                Document::Export => "Could not export backup.",
            };
            let picked = transfer(env, &ctx, doc, &uri, &private, snapshot).ok();
            clear(env);
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| rt.picked(env, picked, fail))
            })
        })?;
        self.changed(env)
    }

    fn picked(&mut self, env: &mut Env, picked: Option<Picked>, fail: &str) -> Result<()> {
        match picked {
            Some(Picked::Exported) => self.message(env, "Backup exported.")?,
            Some(Picked::Backup(data)) => {
                let prompt = Sheet::prompt(
                    "Import backup?",
                    concat!(
                        "Apply saved folders, settings, favorites and play history to this device? ",
                        "Games and account sign-ins stay in place."
                    ),
                    "Import",
                    Command::Restore(Arc::new(data)),
                );
                self.sheets.push(&mut self.h, prompt);
            }
            Some(Picked::Folder(doc, path)) => return self.folder_path(env, doc, &path),
            Some(Picked::Media(changes, update)) => {
                self.h.prefs.accept_saved(changes);
                match update {
                    Updated::Music(msg) => self.message(env, &msg)?,
                    Updated::Wallpapers(paths) => {
                        self.h.wallpapers = paths;
                        self.images.clear();
                    }
                    Updated::GameArt(key, [cover, hero]) => {
                        // A pending scan or package refresh holds the old media paths.
                        if self.h.reading {
                            self.scan(env)?;
                        } else {
                            self.scan_generation += 1;
                        }
                        if let Some(e) = self.h.b.entry_mut(&key) {
                            for (picture, path) in
                                [(&mut e.art.cover, cover), (&mut e.art.hero, hero)]
                            {
                                if picture.path == path {
                                    continue;
                                }
                                if let Some(old) =
                                    picture.replace_custom(&self.h.storage.private, path)
                                {
                                    self.images.forget(&old);
                                }
                            }
                            self.h.b.art_changed(&key);
                            self.h.refresh_layout();
                        }
                    }
                }
            }
            None => self.message(env, fail)?,
        }
        self.changed(env)
    }

    fn clear_media(&self, env: &mut Env, edit: Edit) -> Result<()> {
        let (context, private) = (self.context.clone(), self.h.storage.private.clone());
        let (main, id) = (self.main.clone(), self.id);
        document_queue(env)?.post(env, move |env| {
            let result = edit.save(env, &context, &private).ok();
            clear(env);
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    rt.picked(env, result, "Could not reset media.")
                })
            })
        })
    }
    pub(super) fn check_folder(
        &self,
        env: &mut Env,
        kind: Document,
        path: std::path::PathBuf,
        from_field: bool,
    ) -> Result<()> {
        let (id, serial, main) = (self.id, self.sheets.serial, self.main.clone());
        self.worker.post(env, move |env| {
            let exists = path.is_absolute() && path.is_dir();
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if from_field {
                        if !rt.sheets.resolve_path(serial, &path, exists) {
                            return rt.redraw(env);
                        }
                    } else if !exists {
                        rt.message(env, "Folder not found.")?;
                        return rt.changed(env);
                    }
                    rt.folder_path(env, kind, &path)
                })
            })
        })
    }
    fn folder_path(&mut self, env: &mut Env, kind: Document, path: &Path) -> Result<()> {
        let p = &mut self.h.prefs;
        let label = match kind {
            Document::Screenshots => {
                p.set("screenshotDir", path.to_string_lossy().as_ref());
                "Screenshots folder updated."
            }
            Document::Root => {
                storage::remove_extra(p, path);
                p.set("romRoot", path.to_string_lossy().as_ref());
                p.set("library.setupSeen", true);
                "Primary ROM folder updated."
            }
            Document::Extra => {
                if !storage::add_extra(p, path) {
                    self.message(
                        env,
                        "Folder already in use or the extra folder limit was reached.",
                    )?;
                    return self.changed(env);
                }
                p.set("library.setupSeen", true);
                "Extra ROM folder added."
            }
            _ => return Ok(()),
        };
        self.message(env, label)?;
        if self.h.hw.file_access {
            self.scan(env)?;
        } else {
            self.request_access();
        }
        self.changed(env)
    }
    pub fn setup_folders(&mut self, env: &mut Env) -> Result<()> {
        if !self.h.hw.file_access {
            self.request_access();
            return self.changed(env);
        }
        let storage = self.h.storage.clone();
        let id = self.id;
        let main = self.main.clone();
        let serial = self.sheets.serial;
        let page = self.pages.page();
        self.worker.post(env, move |env| {
            let candidates = storage.candidates();
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.visible && rt.pages.page() == page && rt.sheets.serial == serial {
                        let sheet = documents::roots(&rt.h, candidates);
                        rt.sheets.push(&mut rt.h, sheet);
                        rt.changed(env)?;
                    }
                    Ok(())
                })
            })
        })?;
        self.changed(env)
    }
    pub fn document_action(&mut self, env: &mut Env, c: Command, key: &str) -> Result<()> {
        use Command::*;
        self.sheets.complete();
        match c {
            GrantAccess => {
                let i = crate::players::intent::Intent::uri(
                    "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
                    format!("package:{}", self.h.application),
                );
                if !self.external(env, &i, None)? {
                    self.open_first(
                        env,
                        &[
                            "android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION",
                            "android.settings.SETTINGS",
                        ],
                    )?;
                }
            }
            Pick(doc) => return self.document(env, doc),
            ResetArt => self.clear_media(
                env,
                Edit::Remove(Custom::Cover(key.into()), Some(Custom::Hero(key.into()))),
            )?,
            ResetWallpapers => self.clear_media(
                env,
                Edit::Remove(
                    Custom::Wallpaper { upper: false },
                    Some(Custom::Wallpaper { upper: true }),
                ),
            )?,
            Clear(Document::Image(art)) => self.clear_media(env, Edit::Remove(art, None))?,
            Clear(Document::Track) => self.clear_media(env, Edit::Music(None))?,
            Clear(Document::Screenshots) => {
                self.h.prefs.remove("screenshotDir");
                self.message(env, "Screenshots folder cleared.")?;
                self.scan(env)?;
            }
            ScreenPath => {
                let sheet = documents::path(&self.h);
                self.sheets.push(&mut self.h, sheet);
            }
            Screenshots(path) => return self.check_folder(env, Document::Screenshots, path, false),
            Root(path) => {
                let kind = if self.h.prefs.string("romRoot").is_empty() {
                    Document::Root
                } else {
                    Document::Extra
                };
                return self.check_folder(env, kind, path, false);
            }
            CloseExtra(dir) => {
                storage::remove_extra(&mut self.h.prefs, &dir);
                self.scan(env)?;
                return self.setup_folders(env);
            }
            ResetRoot => {
                self.h.prefs.remove("romRoot");
                self.scan(env)?;
                return self.setup_folders(env);
            }
            Restore(backup) => {
                self.sheets.clear();
                self.h.prefs.apply_backup(Arc::unwrap_or_clone(backup));
                self.h.b = Browser::new(&mut self.h.prefs);
                self.restore_position = None;
                self.h.density = Density::read(&self.h.prefs);
                self.images.clear();
                self.h.clear_focus();
                self.pages.close();
                self.attach(env)?;
                self.scan(env)?;
                self.message(env, "Backup imported.")?;
            }
            _ => unreachable!(),
        }
        self.changed(env)
    }
}
