//! Only framework adapters go in the DEX. The build uses a separate
//! assembler to allocate identifiers, encode instructions and write the file.
use super::A;
use anyhow::{Result, ensure};
use std::fmt::Write;

pub struct Class {
    pub name: &'static str,
    pub parent: &'static str,
    pub access: A,
    pub base: Option<&'static str>,
    pub interfaces: Vec<&'static str>,
    enclosing: Option<&'static str>,
    members: Vec<&'static str>,
    fields: Vec<(A, &'static str, &'static str)>,
    pub methods: Vec<Method>,
}

pub struct Method {
    pub access: A,
    pub name: &'static str,
    pub desc: String,
    body: String,
}

impl Class {
    pub fn new(name: &'static str, parent: &'static str) -> Self {
        Self {
            name,
            parent,
            access: A::PUBLIC,
            base: None,
            interfaces: Vec::new(),
            enclosing: None,
            members: Vec::new(),
            fields: Vec::new(),
            methods: Vec::new(),
        }
    }

    pub fn is_abstract(&self) -> bool {
        self.access.contains(A::ABSTRACT)
    }

    pub fn make_abstract(&mut self) {
        self.access |= A::ABSTRACT;
    }

    pub fn make_final(&mut self) {
        self.access |= A::FINAL;
    }

    pub fn implements(&mut self, interfaces: &[&'static str]) {
        self.interfaces.extend_from_slice(interfaces);
    }

    pub fn overrides(&self) -> impl Iterator<Item = &Method> {
        self.methods
            .iter()
            .filter(|m| !m.access.contains(A::STATIC) && m.name != "<init>")
    }

    // Android parcelable creators carry both halves of the nested class
    // relationship. Derive the descriptor and short name from their owners.
    pub fn static_member(&mut self, member: &mut Self) -> Result<()> {
        ensure!(
            member
                .name
                .strip_prefix(self.name)
                .and_then(|s| s.strip_prefix('$'))
                .is_some_and(|s| !s.is_empty()),
            "{} is not nested in {}",
            member.name,
            self.name
        );
        ensure!(
            member.enclosing.is_none(),
            "{} already has an enclosing class",
            member.name
        );
        member.enclosing = Some(self.name);
        self.members.push(member.name);
        Ok(())
    }

    pub fn add_field(&mut self, flags: A, name: &'static str, ty: &'static str) {
        self.fields.push((flags, name, ty));
    }

    pub fn method(&self, name: &str, desc: &str) -> Option<&Method> {
        self.methods
            .iter()
            .find(|m| m.name == name && m.desc == desc)
    }

    pub fn add_method(
        &mut self,
        access: A,
        name: &'static str,
        desc: impl Into<String>,
        body: impl Into<String>,
    ) {
        self.methods.push(Method {
            access,
            name,
            desc: desc.into(),
            body: body.into(),
        });
    }

    pub fn constructor(
        &mut self,
        base: &'static str,
        desc: impl Into<String>,
        body: impl Into<String>,
    ) {
        self.base = Some(base);
        self.add_method(A::PUBLIC, "<init>", desc, body);
    }

    pub fn native(&mut self, name: &'static str, desc: &str) {
        self.add_method(A::PUBLIC | A::NATIVE, name, desc, "");
    }

    pub fn initializer(&mut self, body: impl Into<String>) {
        self.add_method(A::STATIC, "<clinit>", "()V", body);
    }
}

fn flags(f: &mut String, mut access: A) -> Result<()> {
    for (bit, flag) in [
        (A::PUBLIC, "public"),
        (A::PRIVATE, "private"),
        (A::STATIC, "static"),
        (A::FINAL, "final"),
        (A::ABSTRACT, "abstract"),
        (A::NATIVE, "native"),
    ] {
        if access.contains(bit) {
            write!(f, "{flag} ")?;
            access.remove(bit);
        }
    }
    ensure!(access.is_empty(), "unsupported access flags {access:?}");
    Ok(())
}

impl Class {
    pub fn render(&self) -> Result<String> {
        let mut source = String::new();
        let f = &mut source;
        write!(f, ".class ")?;
        flags(f, self.access)?;
        writeln!(f, "L{};\n.super L{};", self.name, self.parent)?;
        for interface in &self.interfaces {
            writeln!(f, ".implements L{interface};")?;
        }
        if let Some(outer) = self.enclosing {
            let name = &self.name[outer.len() + 1..];
            let access = (self.access | A::STATIC).bits();
            writeln!(
                f,
                r#".annotation system Ldalvik/annotation/EnclosingClass;
    value = L{outer};
.end annotation
.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = {access:#x}
    name = "{name}"
.end annotation"#
            )?;
        }
        if !self.members.is_empty() {
            let members = self.members.join(";, L");
            writeln!(
                f,
                ".annotation system Ldalvik/annotation/MemberClasses;
    value = {{ L{members}; }}
.end annotation"
            )?;
        }
        writeln!(f)?;
        for &(access, name, ty) in &self.fields {
            write!(f, ".field ")?;
            flags(f, access)?;
            writeln!(f, "{name}:{ty}")?;
        }
        for m in &self.methods {
            write!(f, "\n.method ")?;
            flags(f, m.access)?;
            if matches!(m.name, "<init>" | "<clinit>") {
                write!(f, "constructor ")?;
            }
            writeln!(f, "{}{}", m.name, m.desc)?;
            if !m.body.is_empty() {
                writeln!(f, "{}", m.body.trim())?;
            }
            writeln!(f, ".end method")?;
        }
        Ok(source)
    }
}
