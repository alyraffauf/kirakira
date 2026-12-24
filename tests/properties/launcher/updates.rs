use super::*;
use crate::services::update::{notes, trusted, version};
fn tag() -> impl Strategy<Value = String> {
    (
        0u16..5000,
        0u16..5000,
        0u16..5000,
        prop::sample::select(vec![
            "",
            "-rc.1",
            "-beta",
            "-0",
            "-8",
            "-rc.21",
            "-preview.7.draft",
        ]),
    )
        .prop_map(|(a, b, c, pre)| format!("v{a}.{b}.{c}{pre}"))
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn version_precedence(a in tag(), b in tag(), c in tag()) {
        let x = version(&a).unwrap();
        let y = version(&b).unwrap();
        let z = version(&c).unwrap();
        prop_assert_eq!(version(&x.to_string()), Some(x.clone()));
        prop_assert_eq!(version(&format!("{a}+build.9")).unwrap(), x.clone());
        prop_assert_eq!(x.cmp(&y), y.cmp(&x).reverse());
        if x <= y && y <= z {
            prop_assert!(x <= z);
        }
        if !x.pre.is_empty() {
            prop_assert!(x < version(a.split_once('-').unwrap().0).unwrap());
        }
    }

    #[test]
    fn only_the_release_and_its_matching_apk_are_actionable(
        tag in tag(),
        host in prop::sample::select(vec![
            "github.com",
            "gitHub.com",
            "github.example.org",
            "github.com.example.org",
            "example.org@github.com",
            "github.com:80",
        ]),
        filename in prop::sample::select(vec![
            "kirakira.apk",
            "kirakira-arm64-v8a.apk",
            "kirakira-arm64-v8a.apk?download",
            "kirakira-x86.apk",
            "luma.apk",
            "kirakira.apk?download",
            "kirakira.apk/",
            "kirakira.apk#fragment",
            "kirakira.APK",
        ])
    ) {
        let base = format!("https://{host}/alyraffauf/kirakira/releases");
        let url = format!("{base}/download/{tag}/{filename}");
        let page = format!("{base}/tag/{tag}");
        let correct = host.eq_ignore_ascii_case("github.com");
        prop_assert_eq!(
            trusted(&url, Some(&tag), true),
            correct && (filename == "kirakira.apk" || (cfg!(target_arch = "aarch64") && filename == "kirakira-arm64-v8a.apk"))
        );
        prop_assert_eq!(trusted(&page, Some(&tag), false), correct);
        prop_assert!(!trusted(&url, Some("wrong-tag"), true));
        prop_assert!(!trusted(&page, Some(&tag), true));
        prop_assert!(!trusted(&url, Some(&tag), false));
    }

    #[test]
    fn release_notes_fit_android_text_limits(
        parts in prop::collection::vec(
            prop::sample::select(vec![
                "a",
                " ",
                "\n",
                "\r\n",
                "## ",
                "- ",
                "* ",
                "[link](https://example.com)",
                "[unclosed(",
                "**bold**",
                "🎮",
                "🕹️",
                "😀",
            ]),
            0..70,
        ),
        limit in 1usize..=120
    ) {
        let formatted = notes(&parts.concat(), limit);
        prop_assert!(!formatted.is_empty());
        prop_assert!(
            formatted == "No release notes provided."
                || formatted.encode_utf16().count() <= limit + 1
        );
    }
}
