//! Form validation, focus and submission are common to keyboard, touch and pad.
use super::{Body, Form, Home, ResultAction, Sheets, documents, items};
use crate::{launcher::pages::Prompt, services::account::Login};
use std::path::{Path, PathBuf};

pub enum Submission {
    Login(Login),
    Folder(ResultAction),
    Path(PathBuf),
    Invalid,
}

impl Sheets {
    pub fn prompt(&mut self, h: &mut Home, request: Prompt) {
        let sheet = match request {
            Prompt::NewFolder => items::name(None, None),
            Prompt::Music => documents::track(h),
            Prompt::Wallpaper(upper) => documents::wallpaper(h, upper),
            Prompt::ResetWallpapers => documents::reset_wallpapers(),
            Prompt::Screenshots => documents::screenshots(h),
        };
        self.push(h, sheet);
    }
    pub fn submit(&mut self, h: &mut Home) -> Submission {
        let Some(sheet) = self.current_mut() else {
            return Submission::Invalid;
        };
        let Body::Form(form, fields) = &sheet.body else {
            return Submission::Invalid;
        };
        let Some(first) = fields.first() else {
            return Submission::Invalid;
        };
        if let Some(index) = fields.iter().position(|f| f.value.trim().is_empty()) {
            sheet.error = if matches!(form, Form::Folder { .. }) {
                "Enter a name"
            } else {
                "Fill out each field"
            }
            .into();
            sheet.list.index = index;
            return Submission::Invalid;
        }
        match form {
            Form::Login(account) => {
                let values: Vec<_> = fields.iter().map(|f| f.value.as_str()).collect();
                if let Some(login) = Login::from_fields(*account, &values) {
                    Submission::Login(login)
                } else {
                    sheet.error = "Check the fields and try again.".into();
                    Submission::Invalid
                }
            }
            Form::FolderPath => Submission::Path(first.value.trim().into()),
            Form::Folder { .. } => {
                let result = items::folder(h, form.clone(), &first.value);
                self.complete();
                Submission::Folder(result)
            }
        }
    }
    // A pending volume lookup may finish after the user edits or dismisses the field.
    pub fn resolve_path(&mut self, serial: u64, path: &Path, exists: bool) -> bool {
        if self.serial != serial {
            return false;
        }
        let Some(sheet) = self.current_mut() else {
            return false;
        };
        let Body::Form(Form::FolderPath, fields) = &sheet.body else {
            return false;
        };
        if fields
            .first()
            .is_none_or(|f| Path::new(f.value.trim()) != path)
        {
            return false;
        }
        if !exists {
            sheet.error = "Folder not found".into();
            sheet.list.index = 0;
            return false;
        }
        self.pop();
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::home;

    #[test]
    fn field_limits_count_characters_and_only_search_collapses_spaces() {
        use crate::{input::Key, launcher::panels::Field};
        let mut field = Field::password("Password");
        assert!(!field.apply_key(Key::Character('\n'), 3, false));
        assert!(field.apply_key(Key::Space, 3, false));
        assert!(field.apply_key(Key::Character(' '), 3, false));
        assert!(field.apply_key(Key::Character('猫'), 3, false));
        assert!(!field.apply_key(Key::Character('a'), 3, false));
        assert_eq!(field.value, "  猫");
        assert!(field.apply_key(Key::Backspace, 3, false));
        assert_eq!(field.value, "  ");
        assert!(!field.replace_text("secret\n".into(), 12));
        assert!(!field.replace_text("abc猫".into(), 3));
        assert_eq!(field.value, "  ");
        assert!(field.replace_text("猫ab".into(), 3));
        assert_eq!(field.value, "猫ab");

        let mut query = Field::new("Search query", "");
        assert!(!query.apply_key(Key::Space, 3, true));
        assert!(query.apply_key(Key::Character('猫'), 3, true));
        assert!(query.apply_key(Key::Space, 3, true));
        assert!(!query.apply_key(Key::Character(' '), 3, true));
    }
    #[test]
    fn folder_rename_and_creation_share_validation_and_focus() {
        let mut h = home(false);
        let mut stack = Sheets::default();
        stack.prompt(&mut h, Prompt::NewFolder);
        assert!(matches!(stack.submit(&mut h), Submission::Invalid));
        assert_eq!(stack.current().unwrap().list.index, 0);
        stack.current_mut().unwrap().field_mut(0).unwrap().value = "  Adventure  ".into();
        assert!(matches!(
            stack.submit(&mut h),
            Submission::Folder(ResultAction::Changed)
        ));
        assert!(!stack.open());
        assert!(
            h.b.shelf()
                .collections()
                .any(|(_, label)| label == "Adventure")
        );
    }
    #[test]
    fn path_results_are_discarded_after_edits_or_navigation() {
        let mut h = home(false);
        let mut s = Sheets::default();
        let entry = documents::path(&h);
        s.push(&mut h, entry.clone());
        s.current_mut().unwrap().field_mut(0).unwrap().value = "/updated".into();
        let serial = s.serial;
        assert!(!s.resolve_path(serial, Path::new("/old"), true));
        assert!(!s.resolve_path(serial, Path::new("/updated"), false));
        assert_eq!(s.current().unwrap().error, "Folder not found");
        s.pop();
        s.push(&mut h, entry);
        s.current_mut().unwrap().field_mut(0).unwrap().value = "/updated".into();
        assert!(!s.resolve_path(serial, Path::new("/updated"), true));
        assert!(s.resolve_path(s.serial, Path::new("/updated"), true));
        assert!(!s.open());
    }
}
