use super::session::{Session, candidate};
use std::collections::HashSet;
#[derive(Debug, Default)]
pub struct Closed {
    pub games: Vec<Session>,
    pub companions: Vec<String>,
    pub failed: usize,
}

fn owners<'a>(pkg: &'a str, all: &'a [Session]) -> HashSet<&'a str> {
    let mut owners = HashSet::from([pkg]);
    loop {
        let count = owners.len();
        for session in all {
            if session
                .companion_pkgs
                .iter()
                .any(|p| owners.contains(p.as_str()))
            {
                owners.insert(&session.pkg);
            }
        }
        if owners.len() == count {
            return owners;
        }
    }
}

/// Stop games before their companion apps. Unselected and failed games
/// protect every package they still use. Mutually dependent games have no
/// safe first stop, so try them in selection order until a stop fails.
pub fn close(
    snapshot: &[Session],
    all: &[Session],
    apps: bool,
    protected: &[&str],
    mut stop: impl FnMut(&str) -> bool,
) -> Closed {
    let mut result = Closed::default();
    let mut requested: Vec<_> = snapshot
        .iter()
        .filter(|s| {
            all.iter()
                .any(|v| v.key == s.key && v.generation == s.generation)
        })
        .map(|s| (s, owners(&s.pkg, all)))
        .collect();
    let mut eligible: HashSet<_> = requested
        .iter()
        .map(|(s, _)| s.pkg.as_str())
        .filter(|pkg| candidate(pkg) && !protected.contains(pkg))
        .collect();
    // Each owner's set is a subset of its dependents' sets. Close owners
    // first, keeping selection order within a mutually dependent group.
    requested.sort_by_key(|(_, owners)| owners.len());
    for (s, owners) in requested {
        if !owners.is_subset(&eligible) || !stop(&s.pkg) {
            eligible.remove(s.pkg.as_str());
            result.failed += 1;
            continue;
        }
        result.games.push(s.clone());
    }
    if apps {
        let remaining: Vec<_> = all
            .iter()
            .filter(|s| !eligible.contains(s.pkg.as_str()))
            .cloned()
            .collect();
        let mut seen: HashSet<_> = result.games.iter().map(|s| s.pkg.clone()).collect();
        for s in &result.games {
            for pkg in s.targets(true, &remaining, protected) {
                if seen.insert(pkg.clone()) && stop(&pkg) {
                    result.companions.push(pkg);
                }
            }
        }
    }
    result
}
