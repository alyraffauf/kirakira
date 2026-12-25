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
    fn inherit(&mut self, sdk: &mut ZipArchive<File>, name: String) -> Result<()> {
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
            if method == "<init>" && self.visited.len() != 1 {
                continue;
            }
            let signature = class.pool.utf8(m.descriptor_index)?.to_string();
            // A concrete implementation in the closest superclass takes
            // precedence over an inherited abstract declaration.
            self.methods.entry((method, signature)).or_insert(m.access);
        }
        if let Some(parent) = class.super_name()? {
            self.inherit(sdk, parent.to_string())?;
        }
        for interface in class.interfaces() {
            self.inherit(sdk, interface?.to_string())?;
        }
        Ok(())
    }

    fn verify(&self, class: &Class) -> Result<()> {
        for m in class.overrides() {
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
        for ((method, sig), flags) in &self.methods {
            if flags.contains(A::ABSTRACT) {
                ensure!(
                    class.method(method, sig).is_some(),
                    "{} needs {method}{sig}",
                    class.name
                );
            }
        }
        Ok(())
    }
}

// Constructors are not inherited. Only the direct parent can supply the
// constructor referenced by the generated invoke-direct instruction.
pub fn check(platform: &Path, classes: &[Class]) -> Result<()> {
    let mut sdk = ZipArchive::new(File::open(platform)?)?;
    for class in classes {
        let parent = class.parent;
        let init = class.base;
        if let Some(base) = classes.iter().find(|c| c.name == parent) {
            let desc = init.context("missing activity constructor")?;
            ensure!(
                class.overrides().next().is_none() && class.bases().nth(1).is_none(),
                "{} must inherit its callbacks and interfaces from {parent}",
                class.name
            );
            ensure!(
                base.method("<init>", desc).is_some(),
                "{} calls unknown constructor {parent}{desc}",
                class.name
            );
            continue;
        }
        let mut contract = Contract::default();
        for base in class.bases() {
            contract.inherit(&mut sdk, base.to_string())?;
        }
        contract.verify(class)?;
        if let Some(desc) = init {
            ensure!(
                contract
                    .methods
                    .contains_key(&("<init>".into(), desc.into())),
                "{} calls unknown constructor {parent}{desc}",
                class.name
            );
        } else {
            ensure!(
                class.overrides().next().is_none(),
                "{} lacks a super constructor",
                class.name
            );
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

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
