use super::*;
use std::collections::{HashMap, HashSet};

// Parents must be explicit and precede their children. A trailing slash marks a directory.
pub fn parse(bytes: &[u8], size: u64) -> Option<offer::Manifest> {
    let items: offer::Manifest = serde_json::from_slice(bytes).ok()?;
    if items.is_empty() || items.len() > MAX_ITEMS {
        return None;
    }
    let mut seen = HashSet::new();
    let mut dirs = HashSet::new();
    let mut total = 0u64;
    for (name, n) in &items {
        let path = name.strip_suffix('/').unwrap_or(name);
        if name.len() > 2048
            || path.split('/').count() > 64
            || !path.split('/').all(valid_leaf)
            || !seen.insert(path.to_lowercase())
        {
            return None;
        }
        if let Some((parent, _)) = path.rsplit_once('/')
            && !dirs.contains(parent)
        {
            return None;
        }
        if name.ends_with('/') {
            if *n != 0 {
                return None;
            }
            dirs.insert(path);
        }
        total = total.checked_add(*n)?;
    }
    (total == size).then_some(items)
}

fn make_dir(parent: &Path, leaf: &str) -> io::Result<PathBuf> {
    for n in 1..=10000 {
        let path = if n == 1 {
            parent.join(leaf)
        } else {
            parent.join(format!("{leaf} ({n})"))
        };
        match fs::create_dir(&path) {
            Ok(()) => return Ok(path),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    Err(io::Error::other("Too many duplicate folders"))
}
pub fn receive(mut body: impl Read, dir: &Path, items: offer::Manifest) -> io::Result<String> {
    use std::os::windows::fs::MetadataExt;
    let mut folders = HashMap::new();
    folders.insert(String::new(), dir.to_owned());
    let count = items.len();
    for (name, n) in items {
        let path = name.trim_end_matches('/');
        let (parent, leaf) = path.rsplit_once('/').unwrap_or(("", path));
        let base = folders.get(parent).ok_or(io::ErrorKind::InvalidInput)?;
        for p in base.ancestors().take_while(|p| *p != dir) {
            if p.symlink_metadata()?.file_attributes() & 0x400 != 0 {
                return Err(io::ErrorKind::InvalidInput.into());
            }
        }
        if name.ends_with('/') {
            let dest = make_dir(base, leaf)?;
            folders.insert(path.to_string(), dest);
        } else {
            save(&mut body, n, base, leaf)?;
        }
    }
    Ok(format!("{count} items"))
}

#[test]
fn rejects_invalid_trees() {
    for name in [
        "../x",
        "C:/x",
        "x//",
        "x/../a",
        "/root",
        "x\\file",
        "nul.txt",
        "absent/file",
        "x/a:ads",
        "x/",
    ] {
        let data = serde_json::to_vec(&[("x/", 0), (name, 1)]).unwrap();
        assert!(parse(&data, 1).is_none(), "{name}");
    }
    assert!(
        parse(
            br#"[["a/",0],["a/empty/",0],["a/file",5368709120]]"#,
            5368709120
        )
        .is_some()
    );
}
