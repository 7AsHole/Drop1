use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    env,
    ffi::c_void,
    fs::{self, File},
    io::{self, Write},
    path::{Path, PathBuf},
    process::Command,
    ptr::{null, null_mut},
    sync::{
        Mutex, OnceLock,
        atomic::{AtomicBool, Ordering},
    },
    thread,
    time::Duration,
};
use windows_sys::Win32::{
    Foundation::CloseHandle,
    Networking::WinHttp::*,
    System::Threading::{OpenProcess, PROCESS_SYNCHRONIZE, WaitForSingleObject},
};

const CURRENT: &str = env!("CARGO_PKG_VERSION");
const RELEASES_API: &str = "https://api.github.com/repos/7AsHole/Drop1/releases/latest";
const RELEASES_PAGE: &str = "https://github.com/7AsHole/Drop1/releases/latest";
const ASSET_NAME: &str = "Drop1-Windows.exe";
const CHECK_INTERVAL: Duration = Duration::from_secs(6 * 3600);
const MAX_API_BYTES: u64 = 512 * 1024;
const MAX_EXE_BYTES: u64 = 128 * 1024 * 1024;
const MIN_EXE_BYTES: u64 = 100 * 1024;
const WINHTTP_QUERY_LOCATION: u32 = 33;
const ALLOWED_HOSTS: &[&str] = &[
    "api.github.com",
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
];

#[derive(Clone, Debug, PartialEq, Eq)]
struct Release {
    tag: String,
    name: String,
    url: String,
    html_url: String,
    size: u64,
    sha256: Option<String>,
}

#[derive(Clone, Debug)]
enum Phase {
    Idle,
    Checking,
    Current,
    Available(Release),
    Downloading { release: Release, percent: u8 },
    Restarting(String),
    Error(String),
}

struct State {
    phase: Phase,
    notified: Option<String>,
    background: bool,
}

static STATE: OnceLock<Mutex<State>> = OnceLock::new();
static STARTED: AtomicBool = AtomicBool::new(false);

fn state() -> std::sync::MutexGuard<'static, State> {
    STATE
        .get_or_init(|| {
            Mutex::new(State {
                phase: Phase::Idle,
                notified: None,
                background: false,
            })
        })
        .lock()
        .unwrap()
}

pub fn display_version(raw: &str) -> String {
    let trimmed = raw.trim().trim_start_matches(['v', 'V']);
    let core = trimmed.split(['-', '+']).next().unwrap_or(trimmed);
    let parts: Vec<&str> = core.split('.').collect();
    if parts.len() == 3 && parts[2] == "0" {
        format!("{}.{}", parts[0], parts[1])
    } else {
        core.to_owned()
    }
}

pub fn parse_version(raw: &str) -> Option<(u64, u64, u64)> {
    let trimmed = raw.trim().trim_start_matches(['v', 'V']);
    let core = trimmed.split(['-', '+']).next()?;
    let mut nums = [0u64; 3];
    let parts: Vec<&str> = core.split('.').collect();
    if parts.is_empty() || parts.len() > 3 {
        return None;
    }
    for (i, part) in parts.iter().enumerate() {
        if part.is_empty() || !part.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        nums[i] = part.parse().ok()?;
    }
    Some((nums[0], nums[1], nums[2]))
}

pub fn is_newer(remote: &str, local: &str) -> bool {
    matches!((parse_version(remote), parse_version(local)), (Some(r), Some(l)) if r > l)
}

fn split_https(url: &str) -> io::Result<(String, String)> {
    let rest = url
        .strip_prefix("https://")
        .ok_or_else(|| io::Error::other("Update URL must use HTTPS."))?;
    if rest.bytes().any(|b| b.is_ascii_control() || b == b'\\') {
        return Err(io::Error::other("Invalid update URL."));
    }
    let split = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..split];
    if authority.is_empty() || authority.contains('@') {
        return Err(io::Error::other("Invalid update host."));
    }
    let host = authority.strip_suffix(":443").unwrap_or(authority);
    if host.contains(':')
        || !ALLOWED_HOSTS
            .iter()
            .any(|allowed| host.eq_ignore_ascii_case(allowed))
    {
        return Err(io::Error::other(format!(
            "Blocked unexpected update host: {host}"
        )));
    }
    let tail = &rest[split..];
    let path = if tail.is_empty() {
        "/".to_owned()
    } else if tail.starts_with('/') {
        tail.split('#').next().unwrap_or(tail).to_owned()
    } else {
        format!("/{}", tail.split('#').next().unwrap_or(tail))
    };
    Ok((host.to_ascii_lowercase(), path))
}

fn parse_release(data: &Value) -> Option<Release> {
    if data["draft"].as_bool() == Some(true) || data["prerelease"].as_bool() == Some(true) {
        return None;
    }
    let tag = data["tag_name"].as_str()?.trim().to_owned();
    parse_version(&tag)?;
    let name = data["name"]
        .as_str()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&tag)
        .to_owned();
    let html_url = data["html_url"]
        .as_str()
        .filter(|u| u.starts_with("https://github.com/7AsHole/Drop1/"))
        .unwrap_or(RELEASES_PAGE)
        .to_owned();
    let asset = data["assets"]
        .as_array()?
        .iter()
        .find(|a| a["name"].as_str() == Some(ASSET_NAME))?;
    let url = asset["browser_download_url"].as_str()?.to_owned();
    split_https(&url).ok()?;
    let size = asset["size"].as_u64().unwrap_or(0);
    if size > MAX_EXE_BYTES {
        return None;
    }
    let sha256 = asset["digest"]
        .as_str()
        .and_then(|d| d.strip_prefix("sha256:"))
        .filter(|h| h.len() == 64 && h.bytes().all(|b| b.is_ascii_hexdigit()))
        .map(|h| h.to_ascii_lowercase());
    Some(Release {
        tag,
        name,
        url,
        html_url,
        size,
        sha256,
    })
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain([0]).collect()
}

struct HInternet(*mut c_void);
impl HInternet {
    fn new(handle: *mut c_void, label: &str) -> io::Result<Self> {
        if handle.is_null() {
            Err(io::Error::last_os_error()).map_err(|e| io::Error::other(format!("{label}: {e}")))
        } else {
            Ok(Self(handle))
        }
    }
}
impl Drop for HInternet {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                WinHttpCloseHandle(self.0);
            }
        }
    }
}

fn query_status(req: *mut c_void) -> io::Result<u32> {
    let mut status = 0u32;
    let mut len = std::mem::size_of::<u32>() as u32;
    let ok = unsafe {
        WinHttpQueryHeaders(
            req,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            null(),
            (&mut status as *mut u32).cast(),
            &mut len,
            null_mut(),
        )
    };
    if ok == 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(status)
}

fn query_location(req: *mut c_void) -> io::Result<String> {
    let mut len = 0u32;
    unsafe {
        WinHttpQueryHeaders(
            req,
            WINHTTP_QUERY_LOCATION,
            null(),
            null_mut(),
            &mut len,
            null_mut(),
        );
    }
    if len == 0 {
        return Err(io::Error::other("Redirect missing Location header."));
    }
    let mut buf = vec![0u16; (len as usize / 2) + 1];
    let ok = unsafe {
        WinHttpQueryHeaders(
            req,
            WINHTTP_QUERY_LOCATION,
            null(),
            buf.as_mut_ptr().cast(),
            &mut len,
            null_mut(),
        )
    };
    if ok == 0 {
        return Err(io::Error::last_os_error());
    }
    let count = (len as usize / 2).min(buf.len());
    Ok(String::from_utf16_lossy(&buf[..count]))
}

fn http_get(
    start_url: &str,
    max_bytes: u64,
    mut on_chunk: impl FnMut(&[u8], u64) -> io::Result<()>,
) -> io::Result<u64> {
    let agent = wide(&format!("Drop1/{CURRENT}"));
    let session = HInternet::new(
        unsafe {
            WinHttpOpen(
                agent.as_ptr(),
                WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
                null(),
                null(),
                0,
            )
        },
        "WinHttpOpen",
    )?;
    unsafe {
        WinHttpSetTimeouts(session.0, 10_000, 15_000, 15_000, 30_000);
        let policy = WINHTTP_OPTION_REDIRECT_POLICY_NEVER;
        WinHttpSetOption(
            session.0,
            WINHTTP_OPTION_REDIRECT_POLICY,
            (&policy as *const u32).cast(),
            std::mem::size_of::<u32>() as u32,
        );
    }

    let mut current_url = start_url.to_owned();
    for _ in 0..6 {
        let (host, path) = split_https(&current_url)?;
        let whost = wide(&host);
        let wpath = wide(&path);
        let wverb = wide("GET");
        let conn = HInternet::new(
            unsafe { WinHttpConnect(session.0, whost.as_ptr(), 443, 0) },
            "WinHttpConnect",
        )?;
        let req = HInternet::new(
            unsafe {
                WinHttpOpenRequest(
                    conn.0,
                    wverb.as_ptr(),
                    wpath.as_ptr(),
                    null(),
                    null(),
                    null(),
                    WINHTTP_FLAG_SECURE,
                )
            },
            "WinHttpOpenRequest",
        )?;
        let headers = if host == "api.github.com" {
            Some(wide("Accept: application/vnd.github+json\r\n"))
        } else {
            None
        };
        let (hdr_ptr, hdr_len) = match &headers {
            Some(h) => (h.as_ptr(), (h.len().saturating_sub(1)) as u32),
            None => (null(), 0),
        };
        let sent = unsafe { WinHttpSendRequest(req.0, hdr_ptr, hdr_len, null(), 0, 0, 0) };
        if sent == 0 {
            return Err(io::Error::other(format!(
                "Could not connect to {host}: {}",
                io::Error::last_os_error()
            )));
        }
        if unsafe { WinHttpReceiveResponse(req.0, null_mut()) } == 0 {
            return Err(io::Error::other(format!(
                "No response from {host}: {}",
                io::Error::last_os_error()
            )));
        }
        let status = query_status(req.0)?;
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            current_url = query_location(req.0)?;
            continue;
        }
        if status != 200 {
            return Err(io::Error::other(format!(
                "Update server returned HTTP {status}."
            )));
        }
        let mut buf = vec![0u8; 64 * 1024];
        let mut total = 0u64;
        loop {
            let mut read = 0u32;
            if unsafe {
                WinHttpReadData(req.0, buf.as_mut_ptr().cast(), buf.len() as u32, &mut read)
            } == 0
            {
                return Err(io::Error::other(format!(
                    "Download interrupted: {}",
                    io::Error::last_os_error()
                )));
            }
            if read == 0 {
                return Ok(total);
            }
            total = total
                .checked_add(read as u64)
                .filter(|n| *n <= max_bytes)
                .ok_or_else(|| io::Error::other("Update response too large."))?;
            on_chunk(&buf[..read as usize], total)?;
        }
    }
    Err(io::Error::other("Too many redirects while updating."))
}

pub fn status() -> Value {
    let current = display_version(CURRENT);
    let s = state();
    match &s.phase {
        Phase::Idle => json!({"current": current, "state": "idle"}),
        Phase::Checking => json!({"current": current, "state": "checking"}),
        Phase::Current => json!({"current": current, "state": "current"}),
        Phase::Available(rel) => json!({
            "current": current,
            "state": "available",
            "tag": rel.tag,
            "name": rel.name,
            "url": rel.html_url,
            "size": rel.size,
        }),
        Phase::Downloading { release, percent } => json!({
            "current": current,
            "state": "downloading",
            "tag": release.tag,
            "url": release.html_url,
            "size": release.size,
            "progress": percent,
        }),
        Phase::Restarting(tag) => json!({
            "current": current,
            "state": "restarting",
            "tag": tag,
        }),
        Phase::Error(msg) => json!({
            "current": current,
            "state": "error",
            "url": RELEASES_PAGE,
            "message": msg,
        }),
    }
}

pub fn has_update() -> Option<String> {
    let s = state();
    match &s.phase {
        Phase::Available(rel) => Some(rel.tag.clone()),
        _ => None,
    }
}

pub fn check(manual: bool) -> io::Result<Value> {
    {
        let mut s = state();
        if matches!(
            s.phase,
            Phase::Checking | Phase::Downloading { .. } | Phase::Restarting(_)
        ) {
            drop(s);
            return Ok(status());
        }
        if manual {
            s.phase = Phase::Checking;
        }
    }

    let result = (|| -> io::Result<Option<Release>> {
        let mut body = Vec::new();
        http_get(RELEASES_API, MAX_API_BYTES, |chunk, _| {
            body.extend_from_slice(chunk);
            Ok(())
        })?;
        let data: Value = serde_json::from_slice(&body)
            .map_err(|_| io::Error::other("Invalid release information."))?;
        Ok(parse_release(&data))
    })();

    let mut notify_msg = None;
    match result {
        Ok(Some(rel)) if is_newer(&rel.tag, CURRENT) => {
            let mut s = state();
            let should_notify = manual || s.notified.as_deref() != Some(rel.tag.as_str());
            if should_notify {
                s.notified = Some(rel.tag.clone());
                notify_msg = Some((
                    format!("Drop1 {} available", rel.tag),
                    "Right-click the tray icon or open Drop1 to update and restart.".to_owned(),
                ));
            }
            s.phase = Phase::Available(rel);
        }
        Ok(_) => {
            let mut s = state();
            s.phase = Phase::Current;
            if manual {
                notify_msg = Some((
                    "Drop1 is up to date".to_owned(),
                    format!("Running version {}.", display_version(CURRENT)),
                ));
            }
        }
        Err(e) => {
            let mut s = state();
            if manual || matches!(s.phase, Phase::Idle | Phase::Checking) {
                s.phase = Phase::Error(e.to_string());
            }
            if manual {
                notify_msg = Some(("Could not check for updates".to_owned(), e.to_string()));
            }
        }
    }

    if let Some((title, text)) = notify_msg {
        crate::ui::notify(&title, &text);
    }
    Ok(status())
}

pub fn start_background(background: bool) {
    if STARTED.swap(true, Ordering::Relaxed) {
        return;
    }
    state().background = background;
    thread::spawn(|| {
        thread::sleep(Duration::from_secs(10));
        loop {
            let _ = check(false);
            thread::sleep(CHECK_INTERVAL);
        }
    });
}

pub fn install_async() {
    thread::spawn(|| {
        if let Err(e) = install() {
            crate::ui::notify("Update failed", &e.to_string());
        }
    });
}

fn staging_paths(exe: &Path) -> io::Result<(PathBuf, PathBuf)> {
    let dir = exe
        .parent()
        .ok_or_else(|| io::Error::other("Cannot locate Drop1 folder."))?;
    let name = exe
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| io::Error::other("Invalid executable name."))?;
    Ok((
        dir.join(format!("{name}.update")),
        dir.join(format!("{name}.old")),
    ))
}

fn remove_if_exists(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e),
    }
}

fn hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        out.push_str(&format!("{b:02x}"));
    }
    out
}

pub fn install() -> io::Result<()> {
    if crate::transfer::busy() {
        return Err(io::Error::other(
            "Wait for the active transfer to finish before updating.",
        ));
    }
    let (release, background) = {
        let mut s = state();
        let Phase::Available(rel) = s.phase.clone() else {
            return Err(io::Error::other("No update ready to install."));
        };
        s.phase = Phase::Downloading {
            release: rel.clone(),
            percent: 0,
        };
        (rel, s.background)
    };

    let outcome = (|| -> io::Result<()> {
        let exe = env::current_exe()?;
        let (staged, backup) = staging_paths(&exe)?;
        remove_if_exists(&staged)?;
        let _ = remove_if_exists(&backup);

        let mut file = File::create_new(&staged).map_err(|_| {
            io::Error::other(
                "Cannot write in the Drop1 folder. Move Drop1.exe to a writable folder or download manually.",
            )
        })?;
        let mut hasher = Sha256::new();
        let mut magic = Vec::with_capacity(2);
        let mut last_percent = 0u8;

        let download = http_get(&release.url, MAX_EXE_BYTES, |chunk, total| {
            if magic.len() < 2 {
                let take = (2 - magic.len()).min(chunk.len());
                magic.extend_from_slice(&chunk[..take]);
            }
            hasher.update(chunk);
            file.write_all(chunk)?;
            if release.size > 0 {
                let percent = ((total.saturating_mul(100)) / release.size).min(100) as u8;
                if percent != last_percent {
                    last_percent = percent;
                    let mut s = state();
                    if let Phase::Downloading { percent: p, .. } = &mut s.phase {
                        *p = percent;
                    }
                }
            }
            Ok(())
        });

        let total = match download {
            Ok(n) => n,
            Err(e) => {
                drop(file);
                let _ = remove_if_exists(&staged);
                return Err(e);
            }
        };

        let verify = (|| -> io::Result<()> {
            if total < MIN_EXE_BYTES || magic.as_slice() != b"MZ" {
                return Err(io::Error::other("Downloaded file is not a valid Windows executable."));
            }
            if release.size > 0 && total != release.size {
                return Err(io::Error::other("Downloaded file size did not match release."));
            }
            if let Some(expected) = &release.sha256 {
                let actual = hex(&hasher.finalize());
                if !actual.eq_ignore_ascii_case(expected) {
                    return Err(io::Error::other(
                        "Downloaded file checksum did not match release.",
                    ));
                }
            }
            file.sync_all()
        })();

        drop(file);
        if let Err(e) = verify {
            let _ = remove_if_exists(&staged);
            return Err(e);
        }

        if crate::transfer::busy() {
            let _ = remove_if_exists(&staged);
            return Err(io::Error::other(
                "A transfer started while downloading. Try updating again after it finishes.",
            ));
        }

        // Windows allows renaming the running executable, then placing the new file at its original path.
        if let Err(e) = fs::rename(&exe, &backup) {
            let _ = remove_if_exists(&staged);
            return Err(io::Error::other(format!(
                "Could not prepare update replacement: {e}"
            )));
        }
        if let Err(e) = fs::rename(&staged, &exe) {
            let _ = fs::rename(&backup, &exe);
            let _ = remove_if_exists(&staged);
            return Err(io::Error::other(format!(
                "Could not replace Drop1 executable: {e}"
            )));
        }

        let mut cmd = Command::new(&exe);
        cmd.arg("--wait-pid")
            .arg(std::process::id().to_string())
            .arg("--cleanup")
            .arg(&backup);
        if background {
            cmd.arg("--background");
        }
        if let Err(e) = cmd.spawn() {
            let _ = fs::rename(&exe, &staged);
            let _ = fs::rename(&backup, &exe);
            return Err(io::Error::other(format!(
                "Updated, but could not restart Drop1: {e}"
            )));
        }

        state().phase = Phase::Restarting(release.tag.clone());
        crate::ui::notify(
            &format!("Updating to {}", release.tag),
            "Drop1 is restarting with the new version.",
        );
        thread::spawn(|| {
            thread::sleep(Duration::from_millis(500));
            crate::ui::quit();
        });
        Ok(())
    })();

    if let Err(ref e) = outcome {
        let mut s = state();
        s.phase = Phase::Error(e.to_string());
    }
    outcome
}

// Handle post-update wait and stale backup cleanup before binding port 8787.
pub fn startup_cleanup(args: &[String]) -> Option<bool> {
    let mut wait_pid = None;
    let mut cleanup_path = None;
    let mut background = false;
    let mut i = 1;
    while i < args.len() {
        match args[i].as_str() {
            "--wait-pid" => {
                wait_pid = args.get(i + 1).and_then(|v| v.parse::<u32>().ok());
                i += 2;
            }
            "--cleanup" => {
                cleanup_path = args.get(i + 1).map(PathBuf::from);
                i += 2;
            }
            "--background" => {
                background = true;
                i += 1;
            }
            _ => return None,
        }
    }
    if let Some(pid) = wait_pid {
        unsafe {
            let handle = OpenProcess(PROCESS_SYNCHRONIZE, 0, pid);
            if !handle.is_null() {
                WaitForSingleObject(handle, 15_000);
                CloseHandle(handle);
            }
        }
    }
    if let Ok(exe) = env::current_exe()
        && let Ok((staged, backup)) = staging_paths(&exe)
    {
        let _ = remove_if_exists(&staged);
        for _ in 0..10 {
            if remove_if_exists(&backup).is_ok() {
                break;
            }
            thread::sleep(Duration::from_millis(200));
        }
        if let Some(p) = cleanup_path
            && p == backup
        {
            let _ = remove_if_exists(&p);
        }
    }
    Some(background)
}

#[test]
fn version_parsing_and_compare() {
    assert_eq!(parse_version("v1.10"), Some((1, 10, 0)));
    assert_eq!(parse_version("1.10.0"), Some((1, 10, 0)));
    assert_eq!(parse_version("v1.9"), Some((1, 9, 0)));
    assert_eq!(parse_version("v2.0.1-beta"), Some((2, 0, 1)));
    assert_eq!(parse_version("bad"), None);
    assert_eq!(display_version("1.10.0"), "1.10");
    assert_eq!(display_version("1.10.2"), "1.10.2");
    assert!(is_newer("v1.11", "1.10.0"));
    assert!(is_newer("v1.10.1", "1.10.0"));
    assert!(!is_newer("v1.10", "1.10.0"));
    assert!(!is_newer("v1.9", "1.10.0"));
    assert!(is_newer("v1.10", "1.9.0"));
}

#[test]
fn release_validation() {
    assert!(split_https("https://api.github.com/repos/7AsHole/Drop1/releases/latest").is_ok());
    assert!(split_https("https://objects.githubusercontent.com/file.exe").is_ok());
    assert!(split_https("http://github.com/7AsHole/Drop1").is_err());
    assert!(split_https("https://evil.example/Drop1-Windows.exe").is_err());
    assert!(split_https("https://api.github.com@evil.example/x").is_err());

    let sample = json!({
        "tag_name": "v1.11",
        "name": "Drop1 v1.11",
        "html_url": "https://github.com/7AsHole/Drop1/releases/tag/v1.11",
        "draft": false,
        "prerelease": false,
        "assets": [
            {
                "name": "Drop1-Android.apk",
                "browser_download_url": "https://github.com/7AsHole/Drop1/releases/download/v1.11/Drop1-Android.apk",
                "size": 1000000
            },
            {
                "name": "Drop1-Windows.exe",
                "browser_download_url": "https://github.com/7AsHole/Drop1/releases/download/v1.11/Drop1-Windows.exe",
                "size": 1821184,
                "digest": "sha256:5da660939a6cb9acd19909a5dd43b948c3507d5d14c16dc0936d19debc88eff2"
            }
        ]
    });
    let rel = parse_release(&sample).unwrap();
    assert_eq!(rel.tag, "v1.11");
    assert_eq!(rel.size, 1821184);
    assert_eq!(
        rel.sha256.as_deref(),
        Some("5da660939a6cb9acd19909a5dd43b948c3507d5d14c16dc0936d19debc88eff2")
    );
}
