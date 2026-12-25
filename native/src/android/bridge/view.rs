//! Only the panel that received an event can claim it. Hand unconsumed
//! events to that same activity, presentation or view.
use super::*;

fn slot(env: &mut Env, this: &JObject) -> Result<usize> {
    Ok(field!(env, this, "slot", "I")?.i()? as usize)
}
fn key(env: &mut Env, this: &JObject, event: &JObject) -> Result<bool> {
    let id = host(env, this)?;
    Runtime::with(env, id, false, |env, rt| rt.key(env, event))
}
fn joystick(env: &mut Env, this: &JObject, slot: usize, event: &JObject) -> Result<bool> {
    let id = host(env, this)?;
    Runtime::with(env, id, false, |env, rt| rt.motion(env, slot, event))
}

pub(super) fn activity_key<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    event: JObject,
) -> Result<bool> {
    Ok(key(env, &this, &event)?
        || parent!(
            env,
            &this,
            "android/app/Activity",
            "dispatchKeyEvent",
            "(Landroid/view/KeyEvent;)Z",
            obj(&event)
        )?
        .z()?)
}
pub(super) fn activity_motion<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    event: JObject,
) -> Result<bool> {
    Ok(joystick(env, &this, 0, &event)?
        || parent!(
            env,
            &this,
            "android/app/Activity",
            "dispatchGenericMotionEvent",
            "(Landroid/view/MotionEvent;)Z",
            obj(&event)
        )?
        .z()?)
}
pub(super) fn screen_key<'a>(env: &mut Env<'a>, this: JObject<'a>, event: JObject) -> Result<bool> {
    Ok(key(env, &this, &event)?
        || parent!(
            env,
            &this,
            "android/app/Presentation",
            "dispatchKeyEvent",
            "(Landroid/view/KeyEvent;)Z",
            obj(&event)
        )?
        .z()?)
}
pub(super) fn screen_motion<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    event: JObject,
) -> Result<bool> {
    Ok(joystick(env, &this, 1, &event)?
        || parent!(
            env,
            &this,
            "android/app/Presentation",
            "dispatchGenericMotionEvent",
            "(Landroid/view/MotionEvent;)Z",
            obj(&event)
        )?
        .z()?)
}
pub(super) fn down<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    code: i32,
    event: JObject,
) -> Result<bool> {
    Ok(key(env, &this, &event)?
        || parent!(
            env,
            &this,
            "android/view/View",
            "onKeyDown",
            "(ILandroid/view/KeyEvent;)Z",
            Int(code),
            obj(&event)
        )?
        .z()?)
}
pub(super) fn up<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    code: i32,
    event: JObject,
) -> Result<bool> {
    Ok(key(env, &this, &event)?
        || parent!(
            env,
            &this,
            "android/view/View",
            "onKeyUp",
            "(ILandroid/view/KeyEvent;)Z",
            Int(code),
            obj(&event)
        )?
        .z()?)
}
pub(super) fn motion<'a>(env: &mut Env<'a>, this: JObject<'a>, event: JObject) -> Result<bool> {
    let slot = slot(env, &this)?;
    Ok(joystick(env, &this, slot, &event)?
        || parent!(
            env,
            &this,
            "android/view/View",
            "onGenericMotionEvent",
            "(Landroid/view/MotionEvent;)Z",
            obj(&event)
        )?
        .z()?)
}
pub(super) fn touch<'a>(env: &mut Env<'a>, this: JObject<'a>, event: JObject) -> Result<bool> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    Runtime::with(env, id, false, |env, rt| rt.pointer(env, slot, &event))
}
pub(super) fn draw<'a>(env: &mut Env<'a>, this: JObject<'a>, canvas: JObject<'a>) -> Result<()> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    let view = env.cast_local::<graphics::View>(this)?;
    let w = view.get_width(env)?;
    let h = view.get_height(env)?;
    let time = view.get_drawing_time(env)?;
    Runtime::with(env, id, (), |env, rt| {
        rt.draw(env, slot, canvas, w, h, time)
    })
}
pub(super) fn draw_overlay<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    canvas: JObject<'a>,
) -> Result<()> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    let view = env.cast_local::<graphics::View>(this)?;
    let time = view.get_drawing_time(env)?;
    Runtime::with(env, id, (), |env, rt| {
        rt.draw_overlay_view(env, slot, canvas, time)
    })
}
pub(super) fn hover<'a>(env: &mut Env<'a>, this: JObject<'a>, event: JObject) -> Result<bool> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    let handled = Runtime::with(env, id, false, |env, rt| {
        if let Some(d) = rt.display_mut(slot) {
            return d.surface.hover(env, &event);
        }
        Ok(false)
    })?;
    Ok(handled
        || parent!(
            env,
            &this,
            "android/view/View",
            "dispatchHoverEvent",
            "(Landroid/view/MotionEvent;)Z",
            obj(&event)
        )?
        .z()?)
}
pub(super) fn provider<'a>(env: &mut Env<'a>, this: JObject) -> Result<JObject<'a>> {
    field!(
        env,
        &this,
        "access",
        "Landroid/view/accessibility/AccessibilityNodeProvider;"
    )?
    .l()
}
pub(super) fn node<'a>(env: &mut Env<'a>, this: JObject, node: i32) -> Result<JObject<'a>> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    Runtime::with(env, id, JObject::null(), |env, rt| {
        if rt.visible
            && let Some(d) = rt.display_mut(slot)
        {
            return d.surface.info(env, node);
        }
        Ok(JObject::null())
    })
}
pub(super) fn focus<'a>(env: &mut Env<'a>, this: JObject, which: i32) -> Result<JObject<'a>> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    Runtime::with(env, id, JObject::null(), |env, rt| {
        if rt.visible
            && let Some(d) = rt.display_mut(slot)
        {
            let node = d.surface.focus(which);
            if node >= 0 {
                return d.surface.info(env, node);
            }
        }
        Ok(JObject::null())
    })
}
pub(super) fn action<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    node: i32,
    code: i32,
    args: JObject,
) -> Result<bool> {
    let id = host(env, &this)?;
    let slot = slot(env, &this)?;
    Runtime::with(env, id, false, |env, rt| {
        let Some(display) = rt.displays.get_mut(slot).and_then(Option::as_mut) else {
            return Ok(false);
        };
        if !rt.visible
            || !display.surface.tree.accepts(
                node,
                &rt.h.b,
                crate::ui::screen_id(&rt.h, &rt.sheets, &rt.pages),
            )
        {
            return Ok(false);
        }
        let Some((hit, gesture)) = display.surface.perform(env, node, code, &args)? else {
            return Ok(false);
        };
        if hit != crate::ui::Hit::None {
            rt.activate(env, slot, hit, gesture, true)?;
            rt.publish_controls(env)?;
        }
        Ok(true)
    })
}

pub(super) fn changed<'a>(env: &mut Env<'a>, this: JObject<'a>, editable: JObject) -> Result<()> {
    let id = host(env, &this)?;
    Runtime::with(env, id, (), |env, rt| {
        let value = text(env, &editable)?;
        rt.edit(env, &this, value, false)?;
        Ok(())
    })
}
pub(super) fn submit<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    _: JObject,
    _: i32,
    _: JObject,
) -> Result<bool> {
    let id = host(env, &this)?;
    Runtime::with(env, id, false, |env, rt| {
        let editable = call!(env, &this, "getText", "()Landroid/text/Editable;")?.l()?;
        let value = text(env, &editable)?;
        rt.edit(env, &this, value, true)
    })
}
