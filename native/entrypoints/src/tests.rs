use super::*;
use quick_xml::{Reader, events::Event};
use std::collections::BTreeSet;

fn components(manifest: &str) -> Result<BTreeSet<String>> {
    let mut xml = Reader::from_str(manifest);
    let mut package = String::new();
    let mut names = BTreeSet::new();
    loop {
        match xml.read_event()? {
            Event::Start(tag) | Event::Empty(tag) => {
                let attribute = |key: &str| -> Result<String> {
                    let attr = tag
                        .try_get_attribute(key)?
                        .with_context(|| format!("missing {key}"))?;
                    Ok(attr
                        .normalized_value(quick_xml::XmlVersion::Implicit1_0)?
                        .into_owned())
                };
                match tag.name().0 {
                    "manifest" => package = attribute("package")?,
                    "activity" | "provider" | "instrumentation" | "service" | "receiver" => {
                        let mut name = attribute("android:name")?;
                        if name.starts_with('.') {
                            name.insert_str(0, &package);
                        }
                        names.insert(name.replace('.', "/"));
                    }
                    _ => {}
                }
            }
            Event::Eof => return Ok(names),
            _ => {}
        }
    }
}

#[test]
fn both_manifests_resolve_public_no_arg_components() -> Result<()> {
    for (target, manifest) in [
        (
            Target::Launcher,
            include_str!("../../../AndroidManifest.xml"),
        ),
        (
            Target::Reader,
            include_str!("../../../tests/device/AndroidManifest.xml"),
        ),
    ] {
        let classes = adapters(target)?;
        let names = components(manifest)?;
        assert!(!names.is_empty());
        for name in names {
            let class = classes
                .iter()
                .find(|c| c.name == name.as_str())
                .with_context(|| format!("missing {name}"))?;
            assert!(
                class.access.contains(A::PUBLIC) && !class.access.contains(A::ABSTRACT),
                "{name}"
            );
            let ctor = class
                .method("<init>", "()V")
                .with_context(|| format!("no default constructor for {name}"))?;
            assert!(ctor.access.contains(A::PUBLIC), "{name}");
        }
        assert_eq!(
            classes
                .iter()
                .any(|c| c.name == "town/aly/kirakira/check/Reader"),
            target == Target::Reader
        );
        assert_eq!(
            classes.iter().any(|c| c.name == "town/aly/kirakira/Home"),
            target == Target::Launcher
        );
    }
    Ok(())
}

#[test]
fn task_helper_exposes_the_android_process_entry_point() -> Result<()> {
    let classes = adapters(Target::Launcher)?;
    let helper = classes
        .iter()
        .find(|c| c.name == "town/aly/kirakira/TaskSnapshotHelper")
        .context("missing task helper")?;
    let main = helper
        .method("main", "([Ljava/lang/String;)V")
        .context("missing main(String[])")?;
    assert!(main.access.contains(A::STATIC | A::NATIVE | A::PUBLIC));
    Ok(())
}
#[test]
fn every_native_override_has_one_bodyless_dex_declaration() -> Result<()> {
    for target in [Target::Launcher, Target::Reader] {
        let mut names = BTreeSet::new();
        for class in adapters(target)? {
            assert!(names.insert(class.name));
            let source = class.render()?;
            assert_eq!(source.matches(".method ").count(), class.methods.len());
            for method in &class.methods {
                if method.access.contains(A::NATIVE) {
                    let kind = if method.access.contains(A::STATIC) {
                        "static "
                    } else {
                        ""
                    };
                    let declaration = format!(
                        ".method public {kind}native {}{}\n.end method",
                        method.name, method.desc
                    );
                    assert_eq!(source.matches(&declaration).count(), 1, "{declaration}");
                }
            }
        }
    }
    Ok(())
}
#[test]
fn wide_arguments_and_inherited_arguments_have_distinct_registers() -> Result<()> {
    let types = adapters(Target::Launcher)?;
    let source = |suffix: &str| {
        types
            .iter()
            .find(|c| c.name.ends_with(suffix))
            .with_context(|| format!("missing adapter {suffix}"))?
            .render()
    };
    let screen = source("/Screen")?;
    assert!(screen.contains("invoke-direct {p0, p1, p2, p3}, Landroid/app/Presentation;-><init>"));
    assert!(screen.contains("iput p4, p0, Ltown/aly/kirakira/Screen;->host:I"));
    let snap = source("/Snap")?;
    assert!(snap.contains("iput-wide p2, p0, Ltown/aly/kirakira/Snap;->token:J"));
    assert!(snap.contains("iput p4, p0, Ltown/aly/kirakira/Snap;->radius:F"));
    Ok(())
}

#[test]
fn nested_classes_share_one_member_annotation() -> Result<()> {
    let mut outer = Class::new("Outer", "Object");
    let mut first = Class::new("Outer$First", "Object");
    let mut second = Class::new("Outer$Second", "Object");
    outer.static_member(&mut first)?;
    outer.static_member(&mut second)?;
    let source = outer.render()?;
    assert_eq!(source.matches("MemberClasses;").count(), 1);
    assert!(source.contains("LOuter$First;, LOuter$Second;"));
    for member in [first, second] {
        let source = member.render()?;
        assert!(source.contains("value = LOuter;"));
        assert!(source.contains("accessFlags = 0x9"));
    }
    assert!(
        outer
            .static_member(&mut Class::new("Other", "Object"))
            .is_err()
    );
    Ok(())
}

#[test]
fn unsupported_flags_fail_rendering() {
    let mut class = Class::new("Invalid", "Object");
    class.add_field(A::VOLATILE, "bad", "I");
    assert!(class.render().is_err());
}
