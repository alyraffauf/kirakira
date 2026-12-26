//! Keep cold storage, Android preference loading and catalog initialization off
//! the activity thread. Only the activity that started this read can install it.
use super::*;
use online::Online;
type Owned = Global<JObject<'static>>;

thread_local! {
    static STARTING: RefCell<HashMap<i32, Opening>> = RefCell::new(HashMap::new());
}

#[derive(Default)]
struct Visibility {
    started: bool,
    resumed: bool,
    entered: bool,
}
impl Visibility {
    fn event(&mut self, event: Event<'_>) {
        match event {
            Event::Start => self.started = true,
            Event::Resume => self.resumed = true,
            Event::Pause => self.resumed = false,
            Event::Stop => *self = Self::default(),
            Event::Entered => self.entered = true,
            _ => {}
        }
    }
    fn replay(&self) -> impl Iterator<Item = Event<'static>> {
        [
            self.started.then_some(Event::Start),
            (self.resumed && self.started).then_some(Event::Resume),
            (self.entered && self.started).then_some(Event::Entered),
        ]
        .into_iter()
        .flatten()
    }
}

enum Pending {
    Intent(Owned),
    Back,
    Result(i32, i32, Option<Owned>),
    Media(commands::SavedMedia),
}

// A successful import outlives its picker. An opening Home may have
// read the old preferences before the commit reached the main thread.
pub(super) fn retain_media(saved: &commands::SavedMedia) {
    STARTING.with(|pending| {
        for home in pending.borrow_mut().values_mut().filter(|o| o.role == 0) {
            home.pending.push(Pending::Media(saved.clone()));
        }
    });
}
struct Opening {
    activity: Owned,
    context: Context,
    role: i32,
    main: Queue,
    worker: Queue,
    saved: Option<Owned>,
    visibility: Visibility,
    pending: Vec<Pending>,
}

fn retain(env: &mut Env, data: &JObject) -> Result<Option<Owned>> {
    if data.is_null() {
        Ok(None)
    } else {
        Ok(Some(env.new_global_ref(data)?))
    }
}

pub(super) type EarlyScan = std::sync::mpsc::Receiver<(crate::library::storage::Storage, Scan)>;

fn read(env: &mut Env, context: &JObject, role: i32) -> Result<(Home, Online, Option<EarlyScan>)> {
    let application = app_id(env, context)?;
    let prefs = system::prefs(env, context, PREFS)?;
    let storage = system::storage(env, context)?;
    let early_scan = (role == 0).then(|| {
        let (tx, rx) = std::sync::mpsc::sync_channel(1);
        let scan_storage = storage.clone();
        let scan_prefs = prefs.clone();
        std::thread::spawn(move || {
            let data = Scan::read_storage(&scan_storage, &scan_prefs);
            let _ = tx.send((scan_storage, data));
        });
        rx
    });
    let mut home = Home::new(
        application,
        prefs,
        storage,
        hardware::snapshot_startup(env, context),
    );
    home.version = maybe(env, |env| version(env, context)).unwrap_or_default();
    let mut online = Online::default();
    if role == 0 {
        online.read_profiles(env, context, &mut home.info);
    }
    Ok((home, online, early_scan))
}

// Only the main display can own a presentation on the other one. Android can
// launch either activity first when the user changes the default launcher.
fn route_home(env: &mut Env, activity: &JObject, role: i32) -> Result<bool> {
    const REDIRECTED: &str = "primaryLaunch";
    let primary = window::display_id(env, activity)? == 0;
    if role == 2 {
        if primary {
            window::finish(env, activity)?;
            return Ok(true);
        }
        window::secondary_host(env, activity)?;
        // A background launcher or an active companion already owns this pair.
        if STARTING.with(|map| !map.borrow().is_empty())
            || HOSTS.with(|map| !map.borrow().is_empty())
        {
            return Ok(true);
        }
    } else if primary {
        return Ok(false);
    } else {
        // A window manager that ignores the requested display gets a usable
        // single window rather than a cycle of launches.
        let intent = call!(env, activity, "getIntent", "()Landroid/content/Intent;")?.l()?;
        let key = env.new_string(REDIRECTED)?;
        if call!(env, &intent, "hasExtra", "(Ljava/lang/String;)Z", obj(&key))?.z()? {
            return Ok(false);
        }
        // Finish before starting the singleTask Home so the new intent
        // cannot be delivered straight back to the wrong instance.
        window::finish(env, activity)?;
    }
    let mut home = launch::home(&app_id(env, activity)?);
    home.string(REDIRECTED, "1");
    if !maybe(env, |env| {
        launch::start(env, activity, &home, launch::LaunchOptions::on_display(0))
    })
    .unwrap_or(false)
        && role == 0
    {
        launch::start(env, activity, &home, Default::default())?;
    }
    Ok(true)
}

pub fn create(env: &mut Env, activity: &JObject, role: i32, saved: &JObject) -> Result<i32> {
    match role {
        0 | 2 if route_home(env, activity, role)? => return Ok(0),
        3 => {
            window::finish(env, activity)?;
            return Ok(0);
        }
        _ => {}
    }
    system::configure(env, activity)?;
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    let ctx = call!(
        env,
        activity,
        "getApplicationContext",
        "()Landroid/content/Context;"
    )?
    .l()?;
    let context = Arc::new(env.new_global_ref(ctx)?);

    window::immersive(env, activity)?;
    let main = Queue::main(env)?;
    let worker = Queue::worker(env, 2)?;
    let opening = Opening {
        activity: env.new_global_ref(activity)?,
        saved: retain(env, saved)?,
        role,
        context: context.clone(),
        main: main.clone(),
        worker: worker.clone(),
        visibility: Visibility::default(),
        pending: Vec::new(),
    };
    worker.post(env, move |env| {
        let loaded = match read(env, &context, role) {
            Ok(home) => Some(home),
            Err(e) => {
                report(env, &format!("Could not read launcher settings: {e}"));
                None
            }
        };
        main.post(env, move |env| {
            let Some(opening) = STARTING.with(|map| map.borrow_mut().remove(&id)) else {
                return Ok(());
            };
            let Some((home, online, early_scan)) = loaded else {
                opening.worker.close(env);
                launch::toast(
                    env,
                    &opening.activity,
                    "Could not read launcher settings. Try opening KiraKira again.",
                )?;
                return window::finish(env, &opening.activity);
            };
            let worker = opening.worker.clone();
            let result = opening.attach(env, id, home, online, early_scan);
            if result.is_err() {
                preserving_exception(env, |env| worker.close(env));
            }
            result
        })
    })?;
    STARTING.with(|map| map.borrow_mut().insert(id, opening));
    Ok(id)
}
pub fn lifecycle_event(env: &mut Env, id: i32, event: Event<'_>) -> Result<()> {
    if let Event::Destroy = event {
        if let Some(opening) = STARTING.with(|map| map.borrow_mut().remove(&id)) {
            opening.worker.close(env);
            return Ok(());
        }
        return Runtime::destroy(env, id);
    }
    let handled = STARTING.with(|map| -> Result<bool> {
        let Ok(mut map) = map.try_borrow_mut() else {
            return Ok(false);
        };
        let Some(opening) = map.get_mut(&id) else {
            return Ok(false);
        };
        match event {
            Event::Intent(data) if !data.is_null() => opening
                .pending
                .push(Pending::Intent(env.new_global_ref(data)?)),
            Event::Back => opening.pending.push(Pending::Back),
            Event::Save(data) => {
                if let Some(saved) = opening.saved.as_ref() {
                    call!(env, data, "putAll", "(Landroid/os/Bundle;)V", obj(saved))?;
                }
            }
            _ => opening.visibility.event(event),
        }
        Ok(true)
    })?;
    if handled {
        return Ok(());
    }
    Runtime::with(env, id, (), |env, rt| rt.lifecycle(env, event))
}
pub fn activity_result(
    env: &mut Env,
    id: i32,
    request: i32,
    code: i32,
    data: &JObject,
) -> Result<()> {
    let handled = STARTING.with(|map| -> Result<bool> {
        let mut map = map.borrow_mut();
        let Some(opening) = map.get_mut(&id) else {
            return Ok(false);
        };
        opening
            .pending
            .push(Pending::Result(request, code, retain(env, data)?));
        Ok(true)
    })?;
    if handled {
        return Ok(());
    }
    Runtime::with(env, id, (), |env, rt| rt.result(env, request, code, data))
}

impl Opening {
    fn attach(
        self,
        env: &mut Env,
        id: i32,
        mut h: Home,
        online: Online,
        early_scan: Option<EarlyScan>,
    ) -> Result<()> {
        let activity = env.new_local_ref(&self.activity)?;
        let role = self.role;
        h.now = now(env)?;
        h.wall_time = wall();
        let primary = Display::primary(env, &activity, id)?;
        let listener = window::monitor(env, &activity, id)?;
        let mut rt = Runtime {
            id,
            activity: self.activity,
            context: self.context,
            worker: self.worker,
            main: self.main,
            images_worker: Queue::worker(env, 2)?,
            displays: [Some(primary), None],
            pens: Pens::new(env, &activity)?,
            listener,
            companion: None,
            games: if role == 0 {
                play::Games::new(&mut h)
            } else {
                Default::default()
            },
            h,
            sound: Default::default(),
            volume_until: 0,
            handled_volume: false,
            brightness_override: None,
            observers: if role == 0 {
                observe::Observers::new(env, &activity, id)
            } else {
                observe::Observers::companion(env, &activity, id)
            },
            pages: Default::default(),
            sheets: Default::default(),
            protected: false,
            video: Default::default(),
            pending_art: None,
            offered_access: false,
            editor: None,
            online,
            restore_position: None,
            images: Cache::new(graphics::cache::FOREGROUND_BYTES),
            active: false,
            visible: false,
            pad: Pad::default(),
            pad_due: None,
            touch: Default::default(),
            epoch: 0,
            hw_generation: 0,
            audio_generation: 0,
            network_generation: 0,
            scan_generation: 0,
            scan_access: false,
            resume_at: 0,
            role,
        };
        if role == 1 && !rt.bind_companion(env)? {
            play::finish(env, &rt.activity)?;
        } else {
            // Start owns the presentation. A slow read can finish after Stop.
            rt.relayout();
            if role == 0 {
                if let Some(saved) = self.saved {
                    rt.restore(env, &saved)?;
                }
                rt.scan_with(env, early_scan)?;
            }
        }

        HOSTS.with(|hosts| hosts.borrow_mut().insert(id, rt));
        for event in self.visibility.replay() {
            Runtime::with(env, id, (), |env, rt| rt.lifecycle(env, event))?;
        }
        for item in self.pending {
            Runtime::with(env, id, (), |env, rt| match item {
                Pending::Intent(data) => rt.lifecycle(env, Event::Intent(&data)),
                Pending::Back => rt.lifecycle(env, Event::Back),
                Pending::Media(saved) => rt.accept_media(env, saved, false),
                Pending::Result(request, code, data) => rt.result(
                    env,
                    request,
                    code,
                    data.as_deref().unwrap_or(&JObject::null()),
                ),
            })?;
        }
        Ok(())
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn use_latest_window_visibility_when_startup_completes() {
        use Event::*;
        let mut state = Visibility::default();
        for e in [Start, Resume, Entered, Pause] {
            state.event(e);
        }
        assert!(matches!(
            state.replay().collect::<Vec<_>>().as_slice(),
            [Start, Entered]
        ));
        state.event(Stop);
        assert_eq!(state.replay().count(), 0);
        for e in [Start, Resume, Pause, Resume] {
            state.event(e);
        }
        assert!(matches!(
            state.replay().collect::<Vec<_>>().as_slice(),
            [Start, Resume]
        ));
    }
}
