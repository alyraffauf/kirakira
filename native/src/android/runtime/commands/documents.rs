//! Android Storage Access Framework. Work involving a content provider, audio
//! decoder or file transfer stays off the input thread. Only the resulting
//! values are installed into the live launcher.
use crate::android::{
    runtime::{PREFS, Runtime},
    *,
};
use crate::{
    audio::track,
    launcher::dispatch::DocumentAction,
    launcher::panels::{ClearTarget, Command, Document, Sheet, documents},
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
    sync::Arc,
};

// A replacement Home must queue behind an import still finishing for its
// predecessor. Otherwise pruning can delete the other job's unpublished file.
static DOCUMENTS: jobs::Serial = jobs::Serial::new();

enum Picked {
    Folder(Document, PathBuf),
    Media(Edit),
    Backup(prefs::Backup),
    Exported,
}
#[derive(Clone)]
pub(in crate::android::runtime) struct SavedMedia {
    changes: serde_json::Map<String, serde_json::Value>,
    update: Updated,
}
#[derive(Clone)]
enum Updated {
    GameArt(String, [Option<PathBuf>; 2]),
    Wallpapers([Option<PathBuf>; 2]),
    Music(String),
}

enum Edit {
    Set(Custom, Vec<u8>),
    Remove(Custom, Option<Custom>),
    Music(Option<Recording>),
}

struct Recording {
    name: String,
    path: Option<PathBuf>,
    bytes: Vec<u8>,
}

// The picker may return a pipe backed by a remote provider. Keep those
// calls off the queue that publishes media, even across Activity restarts.
#[derive(Default)]
struct Transfers {
    next: u64,
    active: std::collections::HashMap<u64, Option<Document>>,
}
thread_local! {
    static TRANSFERS: std::cell::RefCell<Transfers> = Default::default();
}
impl Transfers {
    fn begin(&mut self, doc: &Document) -> Option<u64> {
        if self.active.len() >= 2 {
            return None;
        }
        self.cancel(doc);
        self.next += 1;
        self.active.insert(self.next, Some(doc.clone()));
        Some(self.next)
    }
    fn cancel(&mut self, doc: &Document) {
        for older in self.active.values_mut() {
            if older.as_ref() == Some(doc) {
                *older = None;
            }
        }
    }
    fn expire(&mut self, id: u64) -> bool {
        // An expired worker still occupies a slot until Android returns.
        self.active.get_mut(&id).and_then(Option::take).is_some()
    }
    fn finish(&mut self, id: u64) -> bool {
        self.active.remove(&id).flatten().is_some()
    }
}

impl Runtime {
    fn transfer_worker(
        env: &mut Env,
        dest: Destination,
        ticket: u64,
        doc: Document,
        uri: jni::objects::Global<JObject<'static>>,
        snapshot: Option<Prefs>,
    ) -> Result<()> {
        let id = dest.id;
        let main = dest.main.clone();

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
        let result = match transfer(env, &dest.context, doc, &uri, snapshot) {
            Ok(picked) => Some(picked),
            Err(error) => {
                report(env, &format!("Document transfer failed: {error}"));
                None
            }
        };
        main.post(env, move |env| {
            if !TRANSFERS.with_borrow_mut(|jobs| jobs.finish(ticket)) {
                return Ok(());
            }
            match result {
                Some(Picked::Media(edit)) => Runtime::save_media(dest, env, edit, fail),
                Some(Picked::Folder(doc, path)) => {
                    Runtime::with(env, id, (), |env, rt| rt.folder_path(env, doc, &path))
                }
                Some(Picked::Backup(data)) => {
                    Runtime::with(env, id, (), |env, rt| rt.confirm_backup(env, data))
                }
                Some(Picked::Exported) => {
                    Runtime::with(env, id, (), |env, rt| rt.message(env, "Backup exported."))
                }
                None => Runtime::with(env, id, (), |env, rt| rt.message(env, fail)),
            }
        })
    }
}
struct Destination {
    id: i32,
    main: jobs::Queue,
    context: window::Context,
    private: PathBuf,
}
impl Runtime {
    fn destination(&self) -> Destination {
        Destination {
            id: self.host.id,
            main: self.host.main.clone(),
            context: self.host.context.clone(),
            private: self.h.storage.private.clone(),
        }
    }
    fn save_media(dest: Destination, env: &mut Env, edit: Edit, fail: &'static str) -> Result<()> {
        DOCUMENTS.post(env, move |env| {
            let saved = match edit.save(env, &dest.context, &dest.private) {
                Ok(saved) => Some(saved),
                Err(error) => {
                    report(env, &format!("Media save failed: {error}"));
                    None
                }
            };
            dest.main.post(env, move |env| match saved {
                Some(saved) => Runtime::media_saved(env, dest.id, saved),
                None => Runtime::with(env, dest.id, (), |env, rt| rt.message(env, fail)),
            })
        })
    }
}

impl Edit {
    // Imports, resets and orphan cleanup share a serial worker. Read the
    // latest preferences here so a queued reset sees any preceding import.
    fn save(self, env: &mut Env, context: &JObject, private: &Path) -> Transfer<SavedMedia> {
        let mut prefs = system::prefs(env, context, PREFS)?;
        let update = match self {
            Self::Set(art, bytes) => {
                prefs.set(art.key(), art.store(private, &bytes)?);
                Self::art_update(&art, &prefs, private)
            }
            Self::Remove(art, other) => {
                art.clear(&mut prefs);
                if let Some(other) = other {
                    other.clear(&mut prefs);
                }
                Self::art_update(&art, &prefs, private)
            }
            Self::Music(Some(recording)) => {
                let track = track::Track::save(
                    private,
                    &recording.name,
                    recording.path.as_deref(),
                    &recording.bytes,
                    |tmp| prepare(env, tmp),
                )?;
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
        Ok(SavedMedia { changes, update })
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
    static AUDIO: jobs::TimedCalls = jobs::TimedCalls::new("audio-probe");
    let path = path.to_path_buf();
    AUDIO
        .run(env, std::time::Duration::from_secs(8), move |env| {
            playable(env, &path).then_some(())
        })
        .is_some()
}

fn playable(env: &mut Env, path: &Path) -> bool {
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
            let bytes = io::read(env, &stream, track::LIMIT_BYTES)?;
            Ok(Picked::Media(Edit::Music(Some(Recording {
                name,
                path,
                bytes,
            }))))
        }
        Document::Image(art) => {
            let bytes = bitmap::import(env, &resolver, uri, &art)?;
            Ok(Picked::Media(Edit::Set(art, bytes)))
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
        if let Some(back) = prompt
            .options
            .iter_mut()
            .find(|o| o.command == Command::Back)
        {
            back.name = "Later".into();
        }
        self.forms.sheets.push(&mut self.h, prompt);
    }
    pub fn document(&mut self, env: &mut Env, doc: Document) -> Result<()> {
        let code = doc.code();
        if self.external(env, &doc.intent(), Some(code))? {
            self.library.pending_art = match doc {
                Document::Image(Custom::Cover(k) | Custom::Hero(k)) => Some(k),
                _ => None,
            };
        } else {
            self.message(env, "No picker is available on this device.")?;
        }
        self.changed(env)
    }
    pub fn result(&mut self, env: &mut Env, request: i32, code: i32, data: &JObject) -> Result<()> {
        let key = Document::takes_art_key(request)
            .then(|| self.library.pending_art.take())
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
        let id = self.host.id;
        let dest = self.destination();
        let snapshot = if doc == Document::Export {
            self.h.b.save_shelf(&mut self.h.prefs);
            Some(self.h.prefs.clone())
        } else {
            None
        };
        let Some(ticket) = TRANSFERS.with_borrow_mut(|jobs| jobs.begin(&doc)) else {
            return self.message(env, "Waiting for the file provider. Try again later.");
        };
        let queued = (|| {
            let worker = jobs::Queue::worker(env, 1)?;
            let result = worker.post(env, move |env| {
                Self::transfer_worker(env, dest, ticket, doc, uri, snapshot)
            });
            finish_with(env, result, |env| {
                worker.close(env);
                Ok(())
            })
        })();
        if let Err(e) = queued {
            TRANSFERS.with_borrow_mut(|jobs| jobs.finish(ticket));
            return Err(e);
        }
        self.host.main.delay(env, 30_000, move |env| {
            if TRANSFERS.with_borrow_mut(|jobs| jobs.expire(ticket)) {
                Runtime::with(env, id, (), |env, rt| {
                    rt.message(env, "The file provider did not respond.")
                })?;
            }
            Ok(())
        })?;
        self.changed(env)
    }

    pub(in crate::android::runtime) fn accept_media(
        &mut self,
        env: &mut Env,
        saved: SavedMedia,
        announce: bool,
    ) -> Result<()> {
        self.h.prefs.accept_saved(saved.changes);
        match saved.update {
            Updated::Music(msg) => {
                if announce {
                    self.message(env, &msg)?;
                }
            }
            Updated::Wallpapers(paths) => {
                self.h.wallpapers = paths;
                self.rig.clear_images(env);
            }
            Updated::GameArt(key, [cover, hero]) => {
                // A pending scan or package refresh holds the old media paths.
                if self.h.reading {
                    self.scan(env)?;
                } else {
                    self.library.scan_generation += 1;
                }
                if self.h.b.edit_art(&key, |art| {
                    for (picture, path) in [(&mut art.cover, cover), (&mut art.hero, hero)] {
                        if picture.path == path {
                            continue;
                        }
                        if let Some(old) = picture.replace_custom(&self.h.storage.private, path) {
                            self.rig.images.forget(&old);
                        }
                    }
                }) {
                    self.h.refresh_layout();
                }
            }
        }
        self.changed(env)
    }
    fn confirm_backup(&mut self, env: &mut Env, data: prefs::Backup) -> Result<()> {
        let prompt = Sheet::prompt(
            "Import backup?",
            concat!(
                "Apply saved folders, settings, favorites and play history to this device? ",
                "Games and account sign-ins stay in place."
            ),
            "Import",
            Command::Restore(Arc::new(data)),
        );
        self.forms.sheets.push(&mut self.h, prompt);

        self.changed(env)
    }
    fn clear_media(&self, env: &mut Env, edit: Edit) -> Result<()> {
        TRANSFERS.with_borrow_mut(|jobs| match &edit {
            Edit::Remove(art, other) => {
                jobs.cancel(&Document::Image(art.clone()));
                if let Some(other) = other {
                    jobs.cancel(&Document::Image(other.clone()));
                }
            }
            Edit::Music(_) => jobs.cancel(&Document::Track),
            Edit::Set(art, _) => jobs.cancel(&Document::Image(art.clone())),
        });
        Self::save_media(self.destination(), env, edit, "Could not reset media.")
    }
    pub(super) fn check_folder(
        &self,
        env: &mut Env,
        kind: Document,
        path: std::path::PathBuf,
        from_field: bool,
    ) -> Result<()> {
        let (id, serial, main) = (
            self.host.id,
            self.forms.sheets.serial,
            self.host.main.clone(),
        );
        self.host.worker.post(env, move |env| {
            let exists = path.is_absolute() && path.is_dir();
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if from_field {
                        if !rt.forms.sheets.resolve_path(serial, &path, exists) {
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
        let id = self.host.id;
        let main = self.host.main.clone();
        let serial = self.forms.sheets.serial;
        let page = self.pages.page();
        self.host.worker.post(env, move |env| {
            let candidates = storage.candidates();
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.life.visible()
                        && rt.pages.page() == page
                        && rt.forms.sheets.serial == serial
                    {
                        let sheet = documents::roots(&rt.h, candidates);
                        rt.forms.sheets.push(&mut rt.h, sheet);
                        rt.changed(env)?;
                    }
                    Ok(())
                })
            })
        })?;
        self.changed(env)
    }
    pub(super) fn document_action(&mut self, env: &mut Env, c: DocumentAction) -> Result<()> {
        use DocumentAction::*;
        self.forms.sheets.complete();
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
            ResetArt(key) => self.clear_media(
                env,
                Edit::Remove(Custom::Cover(key.clone()), Some(Custom::Hero(key))),
            )?,
            ResetWallpapers => self.clear_media(
                env,
                Edit::Remove(
                    Custom::Wallpaper { upper: false },
                    Some(Custom::Wallpaper { upper: true }),
                ),
            )?,
            Clear(ClearTarget::Wallpaper { upper }) => {
                self.clear_media(env, Edit::Remove(Custom::Wallpaper { upper }, None))?
            }
            Clear(ClearTarget::Track) => self.clear_media(env, Edit::Music(None))?,
            Clear(ClearTarget::Screenshots) => {
                self.h.prefs.remove("screenshotDir");
                self.message(env, "Screenshots folder cleared.")?;
                self.scan(env)?;
            }
            ScreenPath => {
                let sheet = documents::path(&self.h);
                self.forms.sheets.push(&mut self.h, sheet);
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
                self.forms.sheets.clear();
                self.h.prefs.apply_backup(Arc::unwrap_or_clone(backup));
                self.h.b = Browser::new(&mut self.h.prefs);
                self.library.restore_position = None;
                self.h.density = Density::read(&self.h.prefs);
                self.rig.clear_images(env);
                self.h.clear_focus();
                self.pages.close();
                self.attach(env)?;
                self.scan(env)?;
                self.message(env, "Backup imported.")?;
            }
        }
        self.changed(env)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn a_late_file_picker_cannot_undo_a_reset_or_replace_a_newer_choice() {
        let mut jobs = Transfers::default();
        let upper = Document::Image(Custom::Wallpaper { upper: true });
        let lower = Document::Image(Custom::Wallpaper { upper: false });
        let old = jobs.begin(&upper).unwrap();
        let other = jobs.begin(&lower).unwrap();
        jobs.cancel(&upper);
        assert!(!jobs.finish(old));
        assert!(jobs.finish(other));

        let first = jobs.begin(&Document::Track).unwrap();
        let next = jobs.begin(&Document::Track).unwrap();
        assert!(jobs.finish(next));
        assert!(!jobs.finish(first));
    }
    #[test]
    fn an_unresponsive_provider_stays_bounded_and_cannot_publish_after_timeout() {
        let mut jobs = Transfers::default();
        let stalled = jobs.begin(&Document::Import).unwrap();
        assert!(jobs.expire(stalled));
        let other = jobs.begin(&Document::Track).unwrap();
        assert!(jobs.begin(&Document::Root).is_none());
        assert!(jobs.finish(other));
        assert!(!jobs.finish(stalled));
        assert!(jobs.begin(&Document::Root).is_some());
    }
}
