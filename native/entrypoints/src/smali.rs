//! Only framework adapters go in the DEX. The build uses a separate
//! assembler to allocate identifiers, encode instructions and write the file.
use super::A;
use std::fmt::{self, Display, Formatter};

pub struct Class {
    pub name: &'static str,
    pub parent: &'static str,
    pub access: A,
    pub base: Option<&'static str>,
    interfaces: Vec<&'static str>,
    annotations: String,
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
            annotations: String::new(),
            fields: Vec::new(),
            methods: Vec::new(),
        }
    }

    pub fn make_abstract(&mut self) {
        self.access |= A::ABSTRACT;
    }

    pub fn implements(&mut self, interfaces: &[&'static str]) {
        self.interfaces.extend_from_slice(interfaces);
    }

    pub fn bases(&self) -> impl Iterator<Item = &'static str> + '_ {
        std::iter::once(self.parent).chain(self.interfaces.iter().copied())
    }

    pub fn overrides(&self) -> impl Iterator<Item = &Method> {
        self.methods
            .iter()
            .filter(|m| !m.access.contains(A::STATIC) && m.name != "<init>")
    }

    // Android parcelable creators carry both halves of the nested class
    // relationship. Derive the descriptor and short name from their owners.
    pub fn static_member(&mut self, member: &mut Self) {
        let name = member
            .name
            .strip_prefix(self.name)
            .and_then(|s| s.strip_prefix('$'))
            .expect("member must be nested in its enclosing class");
        member.annotations = format!(
            r#".annotation system Ldalvik/annotation/EnclosingClass;
    value = L{};
.end annotation
.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x19
    name = "{name}"
.end annotation"#,
            self.name
        );
        self.annotations = format!(
            ".annotation system Ldalvik/annotation/MemberClasses;
    value = {{ L{}; }}
.end annotation",
            member.name
        );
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

fn flags(f: &mut Formatter<'_>, access: A) -> fmt::Result {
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
        }
    }
    Ok(())
}

impl Display for Class {
    fn fmt(&self, f: &mut Formatter<'_>) -> fmt::Result {
        write!(f, ".class ")?;
        flags(f, self.access)?;
        writeln!(f, "L{};\n.super L{};", self.name, self.parent)?;
        for interface in &self.interfaces {
            writeln!(f, ".implements L{interface};")?;
        }
        writeln!(f, "{}", self.annotations)?;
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
        Ok(())
    }
}
