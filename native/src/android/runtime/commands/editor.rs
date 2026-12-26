//! Temporary platform editable over a field in the Rust canvas. Android
//! provides selection, composing input, clipboard and hardware keyboards.
//! No form data is persisted through Android's view state.
use crate::android::{runtime::Runtime, *};
use crate::{
    input::Key,
    launcher::panels::{Body, Command, Field, ResultAction},
    ui::{Hit, Rect, WHITE, Weight},
};
use jni::{
    JValue::{Bool, Float, Int},
    objects::Global,
};
pub struct Editor {
    view: Global<JObject<'static>>,
    serial: u64,
    pub(crate) index: usize,
    bounds: (Rect, f32),
}

fn set_text(env: &mut Env, edit: &JObject, value: &str) -> Result<()> {
    let text = env.new_string(value)?;
    call!(
        env,
        edit,
        "setText",
        "(Ljava/lang/CharSequence;)V",
        obj(&text)
    )?;
    call!(
        env,
        edit,
        "setSelection",
        "(I)V",
        Int(value.encode_utf16().count() as i32)
    )?;
    Ok(())
}

fn editor_layout<'a>(
    env: &mut Env<'a>,
    edit: &JObject,
    r: Rect,
    scale: f32,
) -> Result<JObject<'a>> {
    let params = new!(
        env,
        "android/widget/FrameLayout$LayoutParams",
        "(II)V",
        Int(r.w().round() as i32),
        Int(r.h().round() as i32)
    )?;
    set_field!(env, &params, "gravity", "I", Int(GRAVITY_TOP_LEFT))?;
    set_field!(env, &params, "leftMargin", "I", Int(r.l.round() as i32))?;
    set_field!(env, &params, "topMargin", "I", Int(r.t.round() as i32))?;
    let pad = (Field::PADDING * scale).round() as i32;
    call!(
        env,
        edit,
        "setPadding",
        "(IIII)V",
        Int(pad),
        Int(0),
        Int(pad),
        Int(0)
    )?;
    call!(
        env,
        edit,
        "setTextSize",
        "(IF)V",
        Int(0),
        Float(Field::SIZE * scale)
    )?;
    Ok(params)
}

impl Editor {
    pub(crate) fn reposition(&mut self, env: &mut Env, field: Rect, scale: f32) -> Result<()> {
        let bounds = (field.scale(scale), scale);
        if bounds != self.bounds {
            let params = editor_layout(env, &self.view, bounds.0, scale)?;
            call!(
                env,
                &*self.view,
                "setLayoutParams",
                "(Landroid/view/ViewGroup$LayoutParams;)V",
                obj(&params)
            )?;
            self.bounds = bounds;
        }
        Ok(())
    }
}
impl Runtime {
    pub fn stop_edit(&mut self, env: &mut Env) -> Result<()> {
        let Some(edit) = self.forms.editor.take() else {
            return Ok(());
        };
        let v = &*edit.view;
        let parent = call!(env, v, "getParent", "()Landroid/view/ViewParent;")?.l()?;
        if !parent.is_null() {
            let ctx = call!(env, v, "getContext", "()Landroid/content/Context;")?.l()?;
            let token = call!(env, v, "getWindowToken", "()Landroid/os/IBinder;")?.l()?;
            let ime = service(env, &ctx, "input_method")?;
            if !ime.is_null() && !token.is_null() {
                call!(
                    env,
                    &ime,
                    "hideSoftInputFromWindow",
                    "(Landroid/os/IBinder;I)Z",
                    obj(&token),
                    Int(0)
                )?;
            }
            call!(env, &parent, "removeView", "(Landroid/view/View;)V", obj(v))?;
        }
        if let Some(d) = self.rig.displays[self.forms.sheets.slot(&self.h)].as_ref() {
            call!(env, &*d.surface.view, "requestFocus", "()Z")?;
        }
        Ok(())
    }
    pub fn sync_editor(&mut self, env: &mut Env) -> Result<()> {
        if self
            .forms
            .editor
            .as_ref()
            .is_some_and(|e| e.serial != self.forms.sheets.serial)
        {
            self.stop_edit(env)?;
        }
        let secure = self.forms.sheets.secure();
        if secure != self.forms.protected {
            // A non-secure Presentation gets DROP_INPUT from Android when
            // FLAG_SECURE is set. Keep the sign-in sheet, IME and controller
            // on the primary display in that configuration.
            self.forms.sheets.secure_on_primary = secure
                && self.h.grid_slot() == 1
                && !self.rig.displays[1].as_ref().is_some_and(|d| {
                    maybe(env, |env| {
                        let display = call!(
                            env,
                            &*d.surface.view,
                            "getDisplay",
                            "()Landroid/view/Display;"
                        )?
                        .l()?;
                        Ok(!display.is_null()
                            && call!(env, &display, "getFlags", "()I")?.i()? & 2 != 0)
                    })
                    .unwrap_or(false)
                });
            let slot = self.forms.sheets.slot(&self.h);
            for (i, d) in self.rig.displays.iter().enumerate() {
                let Some(d) = d else { continue };
                let w = window::window(env, d.peer.as_deref().unwrap_or(&self.host.activity))?;
                if secure && i == slot {
                    call!(env, &w, "addFlags", "(I)V", Int(FLAG_SECURE))?;
                } else {
                    call!(env, &w, "clearFlags", "(I)V", Int(FLAG_SECURE))?;
                }
                if i == 1 {
                    if secure && slot == 0 {
                        call!(env, &w, "addFlags", "(I)V", Int(8))?;
                    } else {
                        call!(env, &w, "clearFlags", "(I)V", Int(8))?;
                    }
                }
            }
            if let Some(d) = &self.rig.displays[slot] {
                call!(env, &*d.surface.view, "requestFocus", "()Z")?;
            }
            self.forms.protected = secure;
        }
        Ok(())
    }
    pub fn start_edit(&mut self, env: &mut Env, index: usize) -> Result<()> {
        self.stop_edit(env)?;
        let slot = self.forms.sheets.slot(&self.h);
        let Some(sheet) = self.forms.sheets.current_mut() else {
            return Ok(());
        };
        let Some(d) = &self.rig.displays[slot] else {
            return Ok(());
        };
        let Some(n) = d
            .surface
            .tree
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Field(index))
        else {
            return Ok(());
        };
        let scale = d.surface.scale;
        let r = n.rect.scale(scale);
        sheet.list.index = index;
        let Some(field) = sheet.field(index) else {
            return Ok(());
        };
        let host = &*d.surface.view;
        let ctx = call!(env, host, "getContext", "()Landroid/content/Context;")?.l()?;
        let parent = call!(env, host, "getParent", "()Landroid/view/ViewParent;")?.l()?;
        if parent.is_null() {
            return Ok(());
        }
        let edit = build_editor_view(
            env,
            &ctx,
            self.host.id,
            field,
            self.rig.pens.text.face(Weight::Bold),
            index + 1 < sheet.fields(),
        )?;
        let params = editor_layout(env, &edit, r, scale)?;
        call!(
            env,
            &parent,
            "addView",
            "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V",
            obj(&edit),
            obj(&params)
        )?;
        show_ime(env, &ctx, &edit)?;
        self.forms.editor = Some(Editor {
            view: env.new_global_ref(edit)?,
            index,
            serial: self.forms.sheets.serial,
            bounds: (r, scale),
        });
        self.redraw(env)
    }
    pub fn editing_key(&mut self, env: &mut Env, key: Key, down: bool) -> Result<bool> {
        match key {
            Key::Cancel | Key::Down | Key::Up => {
                if down {
                    self.stop_edit(env)?;
                    if key != Key::Cancel {
                        self.dispatch_key(env, key, false)?;
                    }
                    self.redraw(env)?;
                }
                Ok(true)
            }
            Key::Confirm => {
                if down {
                    self.finish_edit(env)?;
                }
                Ok(true)
            }
            _ => Ok(false),
        }
    }
    fn finish_edit(&mut self, env: &mut Env) -> Result<()> {
        let Some(edit) = self.forms.editor.as_ref() else {
            return Ok(());
        };
        let next = edit.index + 1;
        self.stop_edit(env)?;
        if let Some(s) = self.forms.sheets.current_mut() {
            if matches!(s.body, Body::Search(_)) {
                return self.handle(
                    env,
                    ResultAction::Command(
                        Command::Search(crate::launcher::panels::search::Action::Apply(None)),
                        String::new(),
                    ),
                );
            }
            if next < s.fields() {
                return self.start_edit(env, next);
            }
            s.list.index = s.fields();
            return self.handle(env, ResultAction::Command(Command::Submit, String::new()));
        }
        Ok(())
    }
    pub fn edit(
        &mut self,
        env: &mut Env,
        editor: &JObject,
        value: String,
        done: bool,
    ) -> Result<bool> {
        let Some(edit) = &self.forms.editor else {
            return Ok(false);
        };
        if !env.is_same_object(&*edit.view, editor)? || edit.serial != self.forms.sheets.serial {
            return Ok(false);
        }
        if let Some(s) = self.forms.sheets.current_mut() {
            let limit = if matches!(s.body, Body::Search(_)) {
                crate::launcher::panels::search::QUERY_LIMIT
            } else {
                Field::FORM_LIMIT
            };
            if let Some(field) = s.field_mut(edit.index)
                && !field.replace_text(value, limit)
            {
                call!(
                    env,
                    editor,
                    "removeTextChangedListener",
                    "(Landroid/text/TextWatcher;)V",
                    obj(editor)
                )?;
                let restored = set_text(env, editor, &field.value);
                finish_with(env, restored, |env| {
                    call!(
                        env,
                        editor,
                        "addTextChangedListener",
                        "(Landroid/text/TextWatcher;)V",
                        obj(editor)
                    )
                    .map(drop)
                })?;
                return Ok(true);
            }
            if let Body::Search(search) = &mut s.body {
                search.refresh(&self.h);
            }
            s.error.clear();
        }
        if done {
            self.finish_edit(env)?;
        } else {
            self.redraw(env)?;
        }
        Ok(true)
    }
}

const FLAG_SECURE: i32 = 0x2000;
const GRAVITY_TOP_LEFT: i32 = 0x33;
fn build_editor_view<'a>(
    env: &mut Env<'a>,
    ctx: &JObject,
    id: i32,
    field: &Field,
    face: &JObject,
    next: bool,
) -> Result<JObject<'a>> {
    const TYPE_CLASS_TEXT: i32 = 1;
    const NO_SUGGESTIONS: i32 = 0x80000;
    const PASSWORD: i32 = 0x80;

    const IME_NO_EXTRACT_UI: i32 = 0x10000000;
    const IME_NO_FULLSCREEN: i32 = 0x02000000;
    const ACTION_NEXT: i32 = 5;
    const ACTION_DONE: i32 = 6;
    const AUTOFILL_NO: i32 = 2;
    let edit = new!(
        env,
        "town/aly/kirakira/Editor",
        "(Landroid/content/Context;I)V",
        obj(ctx),
        Int(id)
    )?;
    call!(
        env,
        &edit,
        "setOnEditorActionListener",
        "(Landroid/widget/TextView$OnEditorActionListener;)V",
        obj(&edit)
    )?;
    call!(env, &edit, "setSaveEnabled", "(Z)V", Bool(false))?;
    call!(
        env,
        &edit,
        "setImportantForAutofill",
        "(I)V",
        Int(AUTOFILL_NO)
    )?;
    // Keep the shared focus surface visible through the native editor.
    call!(env, &edit, "setBackgroundColor", "(I)V", Int(0))?;
    call!(env, &edit, "setTextColor", "(I)V", Int(WHITE as i32))?;
    call!(env, &edit, "setHintTextColor", "(I)V", Int(WHITE as i32))?;
    call!(env, &edit, "setSingleLine", "(Z)V", Bool(true))?;
    let input = TYPE_CLASS_TEXT | NO_SUGGESTIONS | if field.secret { PASSWORD } else { 0 };
    call!(env, &edit, "setInputType", "(I)V", Int(input))?;
    call!(
        env,
        &edit,
        "setTypeface",
        "(Landroid/graphics/Typeface;)V",
        obj(face)
    )?;
    let opts = IME_NO_EXTRACT_UI | IME_NO_FULLSCREEN | if next { ACTION_NEXT } else { ACTION_DONE };
    call!(env, &edit, "setImeOptions", "(I)V", Int(opts))?;
    let label = env.new_string(field.placeholder())?;
    call!(
        env,
        &edit,
        "setHint",
        "(Ljava/lang/CharSequence;)V",
        obj(&label)
    )?;
    set_text(env, &edit, &field.value)?;
    // Register after setText to avoid re-entering Runtime::with while HOSTS is borrowed.
    call!(
        env,
        &edit,
        "addTextChangedListener",
        "(Landroid/text/TextWatcher;)V",
        obj(&edit)
    )?;
    Ok(edit)
}
fn show_ime(env: &mut Env, ctx: &JObject, edit: &JObject) -> Result<()> {
    const SHOW_IMPLICIT: i32 = 1;
    call!(env, edit, "requestFocus", "()Z")?;
    let ime = service(env, ctx, "input_method")?;
    if !ime.is_null() {
        call!(
            env,
            &ime,
            "showSoftInput",
            "(Landroid/view/View;I)Z",
            obj(edit),
            Int(SHOW_IMPLICIT)
        )?;
    }
    Ok(())
}
