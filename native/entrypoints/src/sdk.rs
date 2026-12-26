//! Check the overrides and super constructors against the installed SDK.
//! The assembler accepts a newly declared native method even if its name or descriptor
//! is wrong. Android would silently dispatch to the framework version.
use super::{A, Class};
use anyhow::{Context, Result, ensure};
use patchit_classfile::ClassFile;
use std::{
    collections::{BTreeMap, HashSet},
    fs::File,
    io::Read,
    path::Path,
};
use zip::ZipArchive;

#[derive(Default)]
struct Contract {
    methods: BTreeMap<(String, String), A>,
    visited: HashSet<String>,
}

impl Contract {
    fn inherit(
        &mut self,
        sdk: &mut ZipArchive<File>,
        name: String,
        collect_constructors: bool,
    ) -> Result<()> {
        if !self.visited.insert(name.clone()) {
            return Ok(());
        }
        let mut bytes = Vec::new();
        sdk.by_name(&format!("{name}.class"))
            .with_context(|| format!("missing SDK type {name}"))?
            .read_to_end(&mut bytes)?;
        let class = ClassFile::parse(&bytes)?;
        for m in &class.methods {
            if !m.access.intersects(A::PUBLIC | A::PROTECTED) || m.access.contains(A::STATIC) {
                continue;
            }
            let method = class.pool.utf8(m.name_index)?.to_string();
            if method == "<init>" && !collect_constructors {
                continue;
            }
            let signature = class.pool.utf8(m.descriptor_index)?.to_string();
            // A concrete implementation in the closest superclass takes
            // precedence over an inherited abstract declaration.
            self.methods.entry((method, signature)).or_insert(m.access);
        }
        if let Some(parent) = class.super_name()? {
            self.inherit(sdk, parent.to_string(), false)?;
        }
        for interface in class.interfaces() {
            self.inherit(sdk, interface?.to_string(), false)?;
        }
        Ok(())
    }

    fn verify(&self, class: &Class) -> Result<()> {
        for m in class.overrides() {
            ensure!(
                !m.access.contains(A::PRIVATE),
                "private override {}.{}",
                class.name,
                m.name
            );
            let flags = self
                .methods
                .get(&(m.name.to_owned(), m.desc.clone()))
                .with_context(|| format!("unknown override {}.{}{}", class.name, m.name, m.desc))?;
            ensure!(
                !flags.contains(A::FINAL),
                "cannot override final {}.{}",
                class.name,
                m.name
            );
        }
        if class.is_abstract() {
            return Ok(());
        }
        for ((method, sig), flags) in &self.methods {
            if flags.contains(A::ABSTRACT) {
                ensure!(
                    class.overrides().any(|m| m.name == method.as_str()
                        && m.desc == *sig
                        && !m.access.contains(A::ABSTRACT)),
                    "{} needs {method}{sig}",
                    class.name
                );
            }
        }
        Ok(())
    }

    // Walk generated parents first so their implementations take precedence
    // over abstract SDK declarations. Constructors belong only to the direct parent.
    fn generated_parents<'a>(
        &mut self,
        class: &'a Class,
        classes: &'a [Class],
    ) -> Result<Vec<&'a Class>> {
        let mut chain = vec![class];
        let mut current = class;
        while let Some(parent) = classes.iter().find(|c| c.name == current.parent) {
            ensure!(
                self.visited.insert(parent.name.into()),
                "cyclic superclass {}",
                parent.name
            );
            for m in &parent.methods {
                if m.access.intersects(A::PRIVATE | A::STATIC)
                    || (m.name == "<init>" && current.name != class.name)
                {
                    continue;
                }
                self.methods
                    .entry((m.name.into(), m.desc.clone()))
                    .or_insert(m.access);
            }
            chain.push(parent);
            current = parent;
        }
        Ok(chain)
    }
}

pub fn check(platform: &Path, classes: &[Class]) -> Result<()> {
    let file = File::open(platform).with_context(|| format!("open {}", platform.display()))?;
    let mut sdk = ZipArchive::new(file)?;
    for class in classes {
        let mut contract = Contract::default();
        let chain = contract.generated_parents(class, classes)?;
        let sdk_parent = chain.last().context("missing adapter")?.parent;
        let direct_super = class.parent == sdk_parent;
        contract.inherit(&mut sdk, sdk_parent.into(), direct_super)?;
        for adapter in chain.iter().rev() {
            for &interface in &adapter.interfaces {
                contract.inherit(&mut sdk, interface.into(), false)?;
            }
        }
        contract.verify(class)?;
        if let Some(desc) = class.base {
            ensure!(
                contract
                    .methods
                    .contains_key(&("<init>".into(), desc.into())),
                "{} calls unknown constructor {}{desc}",
                class.name,
                class.parent
            );
        } else {
            ensure!(
                class.overrides().next().is_none() && direct_super,
                "{} lacks a super constructor for {}",
                class.name,
                class.parent
            );
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn concrete_subclasses_must_supply_outstanding_callbacks() -> Result<()> {
        let mut parent = Class::new("Base", "java/lang/Object");
        parent.make_abstract();
        parent.native("start", "()V");
        let mut child = Class::new("Worker", "Base");
        let mut api = Contract::default();
        for name in ["start", "run"] {
            api.methods
                .insert((name.into(), "()V".into()), A::PUBLIC | A::ABSTRACT);
        }
        api.verify(&parent)?;
        let mut inherited = Contract::default();
        inherited.generated_parents(&child, &[parent])?;
        for (signature, flags) in api.methods {
            inherited.methods.entry(signature).or_insert(flags);
        }
        assert!(inherited.verify(&child).is_err());
        child.add_method(A::PRIVATE, "run", "()V", "return-void");
        assert!(inherited.verify(&child).is_err());
        child.methods.pop();
        child.native("run", "()V");
        inherited.verify(&child)
    }

    #[test]
    fn reject_mistyped_or_missing_callbacks_before_packaging() {
        let mut api = Contract::default();
        api.methods
            .insert(("run".into(), "()V".into()), A::PUBLIC | A::ABSTRACT);
        api.methods
            .insert(("wait".into(), "()V".into()), A::PUBLIC | A::FINAL);
        let mut worker = Class::new("Worker", "java/lang/Object");
        assert!(api.verify(&worker).is_err());
        worker.native("run", "()V");
        api.verify(&worker).unwrap();
        worker.native("run", "(I)V");
        assert!(api.verify(&worker).is_err());
        worker.methods.pop();
        worker.native("wait", "()V");
        assert!(api.verify(&worker).is_err());
    }
}
