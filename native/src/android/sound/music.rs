use super::*;
#[derive(Clone, PartialEq, Eq)]
pub(in crate::android) struct Theme {
    id: &'static str,
    night: bool,
    pub(in crate::android) custom: String,
    sha: String,
}
impl Theme {
    pub(in crate::android) fn source(&self, storage: &Storage, p: &Prefs) -> PathBuf {
        if let Some(file) = track::resolve(p, &storage.private) {
            return file;
        }
        self.bundled(storage)
    }
    pub(in crate::android) fn bundled(&self, storage: &Storage) -> PathBuf {
        let path = storage
            .cache
            .join("bgm-v1")
            .join(format!("{}.wav", self.id.to_ascii_lowercase()));
        cached(&path, || audio::theme(self.id, self.night));
        path
    }
}
pub(in crate::android) fn open(env: &mut Env, file: &Path) -> Result<Option<Owned>> {
    let mp = new!(env, "android/media/MediaPlayer", "()V")?;
    let ready = maybe(env, |env| {
        let attr = attributes(env, false)?;
        call!(
            env,
            &mp,
            "setAudioAttributes",
            "(Landroid/media/AudioAttributes;)V",
            obj(&attr)
        )?;
        let path = env.new_string(file.to_string_lossy())?;
        call!(
            env,
            &mp,
            "setDataSource",
            "(Ljava/lang/String;)V",
            obj(&path)
        )?;
        call!(env, &mp, "setLooping", "(Z)V", Bool(true))?;
        call!(env, &mp, "setVolume", "(FF)V", Float(0.), Float(0.))?;
        call!(env, &mp, "prepare", "()V")?;
        Ok(())
    })
    .is_some();
    if ready {
        Ok(Some(env.new_global_ref(mp)?))
    } else {
        release(env, &mp);
        Ok(None)
    }
}

#[derive(Default)]
pub(super) enum TrackState {
    #[default]
    Stopped,
    // Remember a failed theme until release or a key change to avoid retrying on every input.
    Failed {
        key: Theme,
    },
    Loading {
        key: Theme,
    },
    Ready {
        key: Theme,
        player: Owned,
        playing: bool,
    },
}
impl TrackState {
    pub(super) fn playing(&self) -> bool {
        matches!(self, Self::Ready { playing: true, .. })
    }
    fn key(&self) -> Option<&Theme> {
        match self {
            Self::Stopped => None,
            Self::Failed { key } | Self::Loading { key } | Self::Ready { key, .. } => Some(key),
        }
    }
}
impl Sound {
    pub(in crate::android) fn drop_music(&mut self, env: &mut Env) {
        self.generation += 1;
        self.tick = false;
        if let TrackState::Ready { player, .. } = std::mem::take(&mut self.track) {
            release(env, &player);
        }
        self.volume = 0.;

        if self.focus != FocusState::Free && self.focus != FocusState::Lost {
            if let Some(listener) = &self.listener {
                listener.abandon(env);
            }
            self.focus = FocusState::Free;
        }
    }
    pub fn music(
        &mut self,
        env: &mut Env,
        h: &Home,
        foreground: Foreground,
        video: bool,
    ) -> Result<Music> {
        let enabled = foreground != Foreground::Hidden && h.prefs.flag(AMBIENT_MUSIC, true);
        let target = Target::evaluate(MusicContext {
            enabled,
            foreground: self.interactive
                && matches!(foreground, Foreground::Launching | Foreground::Browsing),
            launching: foreground == Foreground::Launching,
            suppressed: video || self.external || !self.normal,
            focus: self.focus,
        });
        let current = now(env)?;
        if target.volume == 0. && (target.fade == 0 || !self.track.playing()) {
            if target.release && self.track.key().is_some() {
                self.drop_music(env);
            }
            return Ok(Music::Idle);
        }
        if target.volume > 0. {
            let theme = h.palette();
            let key = Theme {
                id: theme.id,
                night: theme.dark,
                custom: h.prefs.string(CUSTOM_TRACK).into(),
                sha: h.prefs.string(CUSTOM_SHA).into(),
            };
            if self.track.key() != Some(&key) {
                self.drop_music(env);
                self.track = TrackState::Loading { key: key.clone() };
                return Ok(Music::Load(key, self.generation));
            }
        }
        let TrackState::Ready {
            player, playing, ..
        } = &mut self.track
        else {
            return Ok(Music::Idle);
        };
        if !*playing && target.volume > 0. {
            if self.focus == FocusState::Free {
                let Some(listener) = &self.listener else {
                    return Ok(Music::Idle);
                };
                if !listener.request(env)? {
                    self.focus = FocusState::Lost;
                    self.drop_music(env);
                    return Ok(Music::Idle);
                }
                self.focus = FocusState::Granted;
            }
            call!(env, &**player, "start", "()V")?;
            *playing = true;
            self.last = current;
        }
        if self.target_volume != target.volume {
            self.target_volume = target.volume;
            self.last = current;
        }
        let volume = target.step(self.volume, current - self.last);
        if volume != self.volume {
            call!(
                env,
                &**player,
                "setVolume",
                "(FF)V",
                Float(volume),
                Float(volume)
            )?;
            self.volume = volume;
            self.last = current;
        }
        if volume == target.volume {
            if volume == 0. {
                if target.release {
                    self.drop_music(env);
                } else if *playing {
                    call!(env, &**player, "pause", "()V")?;
                    *playing = false;
                }
            }
        } else if !self.tick {
            self.tick = true;
            return Ok(Music::Tick(self.generation));
        }
        Ok(Music::Idle)
    }
    pub fn begin_tick(&mut self, generation: u64) -> bool {
        if self.generation != generation {
            return false;
        }
        self.tick = false;
        true
    }

    pub fn set_track(&mut self, generation: u64, key: &Theme, player: &mut Option<Owned>) -> bool {
        if generation != self.generation
            || !matches!(&self.track, TrackState::Loading { key: pending } if pending == key)
        {
            return false;
        }
        self.track = match player.take() {
            Some(player) => TrackState::Ready {
                key: key.clone(),
                player,
                playing: false,
            },
            None => TrackState::Failed { key: key.clone() },
        };
        true
    }
}
pub enum Music {
    Idle,
    Load(Theme, u64),
    Tick(u64),
}

#[test]
fn stale_failure_cannot_replace_a_new_load_of_the_same_theme() {
    let key = Theme {
        id: "test",
        night: false,
        custom: String::new(),
        sha: String::new(),
    };
    let mut sound = Sound {
        generation: 2,
        track: TrackState::Loading { key: key.clone() },
        ..Default::default()
    };
    assert!(!sound.set_track(1, &key, &mut None));
    assert!(sound.set_track(2, &key, &mut None));
    assert!(sound.track.key() == Some(&key));
    assert!(!sound.set_track(2, &key, &mut None));
}
