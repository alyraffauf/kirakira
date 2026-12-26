//! Touch events target the visible panel. Controllers follow input focus.
use super::*;
pub const UP: i32 = 19;
pub const DOWN: i32 = 20;
pub const LEFT: i32 = 21;
pub const RIGHT: i32 = 22;
pub const ENTER: i32 = 23;
pub const BACK: i32 = 4;
pub const START: i32 = 108;
pub const SWAP: i32 = 109;
pub const X: i32 = 99;
pub const Y: i32 = 100;
pub const L1: i32 = 102;
pub const R1: i32 = 103;
pub const R3: i32 = 107;
const ACTION_DOWN: i32 = 0;
const ACTION_UP: i32 = 1;
const ACTION_MOVE: i32 = 2;
const TOOL_TYPE_FINGER: i32 = 1;
const JOYSTICK: i32 = 0x01000010;
const TOUCH: i32 = 0x1002;
const GAMEPAD: i32 = 0x401;

struct Motion {
    display: i32,
    source: i32,
    down_ms: i64,
}

fn inject(env: &mut Env, ui: &JObject, event: &JObject) -> Result<bool> {
    call!(
        env,
        ui,
        "injectInputEvent",
        "(Landroid/view/InputEvent;Z)Z",
        obj(event),
        Bool(true)
    )?
    .z()
}
impl Driver<'_, '_> {
    pub fn key(&mut self, code: i32) -> Check<()> {
        self.env.with_local_frame(8, |env| -> Check<()> {
            let down = now(env)?;
            for action in [ACTION_DOWN, ACTION_UP] {
                let time = now(env)?;
                let key = new!(
                    env,
                    "android/view/KeyEvent",
                    "(JJIII)V",
                    Long(down),
                    Long(time),
                    Int(action),
                    Int(code),
                    Int(0)
                )?;
                call!(env, &key, "setSource", "(I)V", Int(GAMEPAD))?;
                ensure!(inject(env, &self.ui, &key)?, "Can't send key {code}");
            }
            Ok(())
        })
    }
    pub fn repeat(&mut self, key: i32, count: usize) -> Check<()> {
        for _ in 0..count {
            self.key(key)?;
        }
        Ok(())
    }
    pub fn touch_mode(&mut self) -> Check<()> {
        call!(
            self.env,
            &*self.reader,
            "setInTouchMode",
            "(Z)V",
            Bool(true)
        )?;
        Ok(())
    }
    fn input_display(&mut self, preferred: i32) -> Check<i32> {
        self.wait_windows(
            "launcher controller focus",
            Duration::from_secs(4),
            |windows| {
                let mut focus = windows.iter().filter(|w| w.focused && w.package == PACKAGE);
                focus
                    .clone()
                    .find(|w| w.display == preferred)
                    .or_else(|| focus.next())
                    .map(|w| w.display)
            },
        )
    }
    pub fn scroll_to(&mut self, page: &str, label: &str) -> Check<()> {
        let mut previous = None;
        let start = Instant::now();
        loop {
            let row = self.wait_with(label, |n, nodes| {
                n.selected
                    && previous.as_ref() != Some(&n.label)
                    && nodes
                        .iter()
                        .any(|list| list.list() && list.label == page && list.window == n.window)
            })?;
            if row.label == label
                || row
                    .label
                    .strip_prefix(label)
                    .is_some_and(|s| s.starts_with(", "))
            {
                return Ok(());
            }
            ensure!(
                start.elapsed() < Duration::from_secs(10),
                "Could not reach {label}"
            );
            previous = Some(row.label);
            self.key(DOWN)?;
        }
    }
    pub fn stick(&mut self, preferred: i32, x: f32, y: f32, hold: u64) -> Check<()> {
        let display = self.input_display(preferred)?;
        let motion = Motion {
            display,
            source: JOYSTICK,
            down_ms: now(self.env)?,
        };
        for (dx, dy, wait) in [(x, y, 0), (0., 0., hold)] {
            if wait != 0 {
                sleep(Duration::from_millis(wait));
            }
            self.motion(&motion, ACTION_MOVE, (dx, dy))?;
        }
        Ok(())
    }
    pub fn move_game(&mut self) -> Check<()> {
        self.open("Open Game Boy Advance")?;
        let game = self.wait_for("sample game", |n| {
            n.selected && n.label.starts_with("Example, ")
        })?;
        let back = self.find("Back to Home")?.bounds;
        let b = game.bounds;
        let start = ((b.l + b.r) as f32 / 2., (b.t + b.b) as f32 / 2.);
        let motion = Motion {
            display: game.display,
            source: TOUCH,
            down_ms: now(self.env)?,
        };
        self.motion(&motion, ACTION_DOWN, start)?;
        self.find("Cancel move")?;
        let hover = ((back.l + back.r) as f32 / 2., (back.t + back.b) as f32 / 2.);
        self.motion(&motion, ACTION_MOVE, hover)?;
        self.wait_for("Home while holding the game", |n| {
            n.label.starts_with("Settings, folder,")
        })?;
        let end = (
            game.win_bounds.width() as f32 * 0.65,
            game.win_bounds.height() as f32 * 0.55,
        );
        self.motion(&motion, ACTION_MOVE, end)?;
        self.motion(&motion, ACTION_UP, end)?;
        self.find("Settings, folder, 6 sections")?;
        self.wait_for("game selected on Home", |n| {
            n.selected && n.label.starts_with("Example, ")
        })?;
        self.key(Y)?;
        self.click("Move")?;
        self.click("Tray")?;
        self.wait_for("game in tray", |n| {
            n.selected && n.label.starts_with("Tray, Example,")
        })?;
        ensure!(!self.nodes.iter().any(|n| n.label.starts_with("Example, ")));
        self.key(Y)?;
        self.click("Move")?;
        self.click("Game Boy Advance")?;
        self.find("Back to Home")?;
        self.wait_for("game selected inside system", |n| {
            n.selected && n.label.starts_with("Example, ")
        })?;
        self.click("Back to Home")?;
        self.find("Settings, folder, 6 sections")?;
        ensure!(!self.nodes.iter().any(|n| n.label.starts_with("Example, ")));
        Ok(())
    }
    pub fn swipe(&mut self, node: &Node, from: (f32, f32), to: (f32, f32)) -> Check<()> {
        ensure!(
            self.sdk >= 34,
            "A display-targeted swipe requires Android 14"
        );
        let b = node.win_bounds;
        let motion = Motion {
            display: node.display,
            source: TOUCH,
            down_ms: now(self.env)?,
        };
        let point = |t: f32| {
            (
                b.l as f32 + (from.0 + (to.0 - from.0) * t) * b.width() as f32,
                b.t as f32 + (from.1 + (to.1 - from.1) * t) * b.height() as f32,
            )
        };
        self.motion(&motion, ACTION_DOWN, point(0.))?;
        for i in 1..=6 {
            sleep(Duration::from_millis(20));
            self.motion(&motion, ACTION_MOVE, point(i as f32 / 6.))?;
        }
        self.motion(&motion, ACTION_UP, point(1.))
    }
    fn motion(
        &mut self,
        &Motion {
            display,
            source,
            down_ms: down,
        }: &Motion,
        action: i32,
        point: (f32, f32),
    ) -> Check<()> {
        self.env.with_local_frame(16, |env| -> Check<()> {
            let at = now(env)?;
            let (x,y) = point;
            // An untargeted joystick can block on a secondary dialog.
            let event = if self.sdk >= 34 {
                let ptr = new!(env, "android/view/MotionEvent$PointerProperties", "()V")?;
                set_field!(env, &ptr, "id", "I", Int(0))?;
                let axes = new!(env, "android/view/MotionEvent$PointerCoords", "()V")?;
                set_field!(env, &axes, "x", "F", Float(x))?;
                set_field!(env, &axes, "y", "F", Float(y))?;
                if source == TOUCH {
                    set_field!(env, &ptr, "toolType", "I", Int(TOOL_TYPE_FINGER))?;
                    set_field!(env, &axes, "pressure", "F", Float(1.))?;
                }
                let properties = env.new_object_array(1,jni::jni_str!("android/view/MotionEvent$PointerProperties"),&ptr)?;
                let coords = env.new_object_array(1,jni::jni_str!("android/view/MotionEvent$PointerCoords"),&axes)?;
                static_call!(env,"android/view/MotionEvent","obtain",
                    "(JJII[Landroid/view/MotionEvent$PointerProperties;[Landroid/view/MotionEvent$PointerCoords;IIFFIIIIII)Landroid/view/MotionEvent;",
                    Long(down),Long(at),Int(action),Int(1),obj(&properties),obj(&coords),
                    Int(0),Int(0),Float(1.),Float(1.),Int(0),Int(0),Int(source),Int(display),Int(0),Int(0))?.l()?
            } else {
                let event = static_call!(env,"android/view/MotionEvent","obtain","(JJIFFI)Landroid/view/MotionEvent;",
                    Long(down),Long(at),Int(action),Float(x),Float(y),Int(0))?.l()?;
                call!(env, &event, "setSource", "(I)V", Int(source))?;
                event
            };
            let sent = inject(env, &self.ui, &event)?;
            call!(env,&event,"recycle","()V")?;
            ensure!(sent,"Could not send motion on display {display}");
            Ok(())
        })
    }
}
