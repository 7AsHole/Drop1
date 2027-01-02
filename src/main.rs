#![windows_subsystem = "windows"]
mod clipboard;
mod direct;
mod discovery;
mod hub;
mod offer;
mod selection;
mod ui;
mod update;
use percent_encoding::percent_decode_str;
use std::{
    env,
    fs::{self, File},
    io::{self, Read, Write},
    net::{Ipv4Addr, TcpListener, TcpStream, UdpSocket},
    path::{Path, PathBuf},
    thread,
    time::Duration,
};

const MAX_ITEMS: usize = 8192;
mod transfer;
mod tree;

fn main() {
    if let Err(e) = run() {
        ui::error(&e.to_string())
    }
}
fn run() -> io::Result<()> {
    if env::args().nth(1).as_deref() == Some("--selection") {
        return selection::run(env::args().nth(2).unwrap_or_default()).map_err(io::Error::other);
    }
    let staged = env::args().nth(1).as_deref() == Some("--staged");
    if env::args().nth(1).as_deref() == Some("--dashboard") {
        ui::launch();
        return Ok(());
    }
    if env::args().nth(1).as_deref() == Some("--trees") {
        let paths = rfd::FileDialog::new().pick_folders().unwrap_or_default();
        println!("{}", serde_json::to_string(&paths)?);
        return Ok(());
    }
    if env::args().nth(1).as_deref() == Some("--pick") {
        let paths = rfd::FileDialog::new().pick_files().unwrap_or_default();
        println!("{}", serde_json::to_string(&paths)?);
        return Ok(());
    }
    if env::args().nth(1).as_deref() == Some("--folder") {
        if let Some(p) = rfd::FileDialog::new().pick_folder() {
            println!("{}", p.display())
        }
        return Ok(());
    }
    let raw_args: Vec<String> = env::args().collect();
    let updated_bg = update::startup_cleanup(&raw_args);
    let directed = env::args().nth(1).as_deref() == Some("--to");
    let send = staged || directed || env::args().nth(1).as_deref() == Some("--send");
    let quiet = updated_bg.unwrap_or_else(|| env::args().nth(1).as_deref() == Some("--background"));
    let selection = if staged {
        env::args()
            .nth(2)
            .and_then(|s| s.parse::<usize>().ok())
            .ok_or_else(|| io::Error::other("Invalid selection"))?
    } else if send {
        hub::stage(
            env::args()
                .skip(if directed { 3 } else { 2 })
                .map(PathBuf::from)
                .collect(),
            if directed { env::args().nth(2) } else { None },
        )?
    } else {
        0
    };

    if env::args().nth(1).as_deref() == Some("--prompt") {
        let args: Vec<_> = env::args().collect();
        ui::prompt(&args[2], &args[3], &args[4]);
        return Ok(());
    }
    let fixed = if updated_bg.is_some() {
        None
    } else {
        env::args()
            .nth(1)
            .filter(|_| !quiet && !send)
            .map(|arg| {
                arg.parse::<Ipv4Addr>()
                    .map_err(|_| io::Error::other("Pass a local IPv4 address"))
            })
            .transpose()?
    };
    let ip = fixed
        .or_else(discovery::current)
        .unwrap_or(Ipv4Addr::UNSPECIFIED);
    if fixed.is_some() && !(ip.is_private() || ip.is_loopback()) {
        return Err(io::Error::other("Specify a private LAN IPv4 address"));
    }
    let dir = PathBuf::from(
        env::var_os("USERPROFILE")
            .or_else(|| env::var_os("HOME"))
            .ok_or_else(|| io::Error::other("Missing home folder"))?,
    )
    .join("Downloads/Drop");
    let bind_ip = if ip.is_loopback() {
        ip
    } else {
        Ipv4Addr::UNSPECIFIED
    };
    let listener = match TcpListener::bind((bind_ip, 8787)) {
        Ok(l) => l,
        Err(e) if e.kind() == io::ErrorKind::AddrInUse && !ip.is_loopback() => {
            ui::reopen(selection)?;
            return Ok(());
        }
        Err(e) => return Err(e),
    };
    fs::create_dir_all(&dir)?;
    let code = format!(
        "{:08}",
        getrandom::u32().map_err(io::Error::other)? % 100_000_000
    );
    println!(
        "Drop | Trusted Wi-Fi only (unencrypted)\nOpen http://{ip}:8787 on your phone\nCode: {code}\nSaving to {}\nCtrl+C to stop",
        dir.display()
    );
    // On Windows another app can own 127.0.0.1:8787 despite our wildcard bind.
    let dashboard = if ip.is_loopback() {
        None
    } else {
        Some(TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?)
    };
    let dashboard_addr = dashboard.as_ref().unwrap_or(&listener).local_addr()?;
    hub::init(ip, &code, &dir, dashboard_addr)?;
    if !ip.is_loopback() {
        discovery::start(fixed);
        update::start_background(quiet);
    }
    if !ip.is_loopback()
        && (!quiet || env::args().any(|arg| arg == "--refresh-shortcuts"))
        && let Err(e) = hub::refresh_shortcuts()
    {
        ui::error(&format!("Could not refresh existing Drop1 shortcuts. {e}"));
    }
    if ip.is_loopback() {
        println!("{}", hub::dashboard());
    }
    thread::spawn(move || ui::tray(!quiet && !ip.is_loopback(), selection));
    thread::scope(|scope| {
        // Bound concurrency even if browsers open speculative connections.
        let servers = std::iter::once((&listener, false, 4))
            .chain(dashboard.as_ref().map(|server| (server, true, 2)));
        for (server, admin_only, workers) in servers {
            for _ in 0..workers {
                scope.spawn(move || {
                    for stream in server.incoming() {
                        let Ok(mut stream) = stream else { break };
                        if let Err(e) = handle(&mut stream, admin_only) {
                            eprintln!("Connection ended: {e}");
                        }
                        // Let Windows deliver an early rejection before closing with unread input.
                        let _ = stream.shutdown(std::net::Shutdown::Write);
                        let _ = stream.set_read_timeout(Some(Duration::from_millis(250)));
                        let start = std::time::Instant::now();
                        let mut discard = [0; 8192];
                        while start.elapsed() < Duration::from_millis(500) {
                            if !matches!(stream.read(&mut discard), Ok(1..)) {
                                break;
                            }
                        }
                    }
                });
            }
        }
    });
    Ok(())
}

fn reply(s: &mut TcpStream, status: &str, body: &str) -> io::Result<()> {
    let mime = if body.starts_with("<!doctype html>") {
        "text/html"
    } else {
        "text/plain"
    };
    write!(
        s,
        "HTTP/1.1 {status}\r\nConnection: close\r\nContent-Type: {mime}; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\n\r\n{body}",
        body.len()
    )
}

fn handle(s: &mut TcpStream, admin_only: bool) -> io::Result<()> {
    let local = s.local_addr()?.ip();
    let alternate = !hub::on_lan(local, s.peer_addr()?.ip());
    if alternate
        && !(direct::active()
            && matches!((local,s.peer_addr()?.ip()),(std::net::IpAddr::V4(a),std::net::IpAddr::V4(b)) if a.is_private()&&b.is_private()))
    {
        return Ok(());
    }
    s.set_read_timeout(Some(Duration::from_secs(15)))?;
    s.set_write_timeout(Some(Duration::from_secs(15)))?;
    let mut buf = [0u8; 16384];
    let mut used = 0;
    let end = loop {
        if used == buf.len() {
            return reply(s, "431 Too Large", "Headers too large");
        }
        let n = s.read(&mut buf[used..])?;
        if n == 0 {
            return Ok(());
        }
        let start = used.saturating_sub(3);
        used += n;
        if let Some(i) = buf[start..used].windows(4).position(|w| w == b"\r\n\r\n") {
            break start + i + 4;
        }
    };
    let mut headers = [httparse::EMPTY_HEADER; 64];
    let mut req = httparse::Request::new(&mut headers);
    if !matches!(req.parse(&buf[..end]), Ok(httparse::Status::Complete(_))) {
        return reply(s, "400 Bad Request", "Invalid request");
    }
    if admin_only
        && !req
            .path
            .is_some_and(|p| matches!(p, "/admin" | "/logo") || p.starts_with("/admin/"))
    {
        return reply(s, "404 Not Found", "Dashboard only");
    }
    if !alternate && req.method == Some("GET") && req.path == Some("/") {
        return reply(s, "200 OK", include_str!("phone.html"));
    }
    let header = |key: &str| {
        let mut matches = req
            .headers
            .iter()
            .filter(|h| h.name.eq_ignore_ascii_case(key));
        let value = matches.next()?.value;
        if matches.next().is_some() {
            return None;
        }
        std::str::from_utf8(value).ok()
    };
    let peer = s.peer_addr()?.ip();
    let path = req.path.unwrap_or_default();
    let method = req.method.unwrap_or_default();
    if method == "POST" && path == "/discover" {
        return hub::verify(
            s,
            header("X-Nonce").unwrap_or_default(),
            header("X-Proof").unwrap_or_default(),
        );
    }
    let supplied = header("X-Drop-Code").unwrap_or_default();
    let session = hub::session(supplied, peer);
    let token = session.as_deref().unwrap_or(supplied);
    let _lease = if alternate {
        let Some(lease) = session.as_deref().and_then(direct::acquire) else {
            return reply(s, "403 Forbidden", "Session required");
        };
        Some(lease)
    } else {
        None
    };
    if method == "POST" && matches!(path, "/direct" | "/direct/end") && session.is_some() {
        if path == "/direct/end" {
            direct::finish(token);
            return reply(s, "200 OK", "ok");
        }
        return match hub::start_direct(token) {
            Ok(()) => reply(s, "200 OK", "ready"),
            Err(_) => reply(s, "503 Unavailable", "Use Wi-Fi"),
        };
    }
    if path.starts_with("/admin")
        || matches!(
            path,
            "/logo" | "/name" | "/pair" | "/inbox" | "/ping" | "/unpair"
        )
        || path.starts_with("/get/")
        || path.starts_with("/reject/")
    {
        return hub::route(
            s,
            method,
            path,
            token,
            header("X-Device").unwrap_or_default(),
            header("X-Value").unwrap_or_default(),
        );
    }
    if !hub::authorized(token) {
        thread::sleep(Duration::from_millis(500));
        return reply(s, "403 Forbidden", "Pair again with your laptop.");
    }
    if req
        .headers
        .iter()
        .any(|h| h.name.eq_ignore_ascii_case("Transfer-Encoding"))
    {
        return reply(s, "400 Bad Request", "Send a file with a known size.");
    }

    if req.method == Some("GET")
        && let Some(id) = path.strip_prefix("/offer/")
    {
        let status = offer::check(peer, token, id, None).unwrap_err();
        return reply(s, "200 OK", status);
    }
    let offering = req.method == Some("POST") && path == "/offer";
    if !offering && !(req.method == Some("PUT") && path.starts_with("/upload/")) {
        return reply(s, "404 Not Found", "Reload the Drop page on your phone.");
    }
    let size_header = if offering {
        "X-Drop-Size"
    } else {
        "Content-Length"
    };
    let Some(size) = header(size_header).and_then(|s| s.parse::<u64>().ok()) else {
        return reply(s, "411 Length Required", "Missing size");
    };
    if size > i64::MAX as u64 {
        return reply(s, "413 Invalid Size", "Invalid file size.");
    }
    if offering {
        let tree = if header("X-Tree") == Some("16") {
            let Some(n) = header("Content-Length")
                .and_then(|v| v.parse::<usize>().ok())
                .filter(|n| *n <= 4 * 1024 * 1024)
            else {
                return reply(s, "413 Invalid", "Selection metadata too large");
            };
            if header("Expect") == Some("100-continue") {
                s.write_all(b"HTTP/1.1 100 Continue\r\n\r\n")?;
            }
            let mut bytes = vec![0; n];
            buf[end..used].chain(&mut *s).read_exact(&mut bytes)?;
            let Some(items) = tree::parse(&bytes, size) else {
                return reply(
                    s,
                    "400 Invalid",
                    "Invalid selection. Check file names and sizes.",
                );
            };
            Some(items)
        } else {
            None
        };
        let Some(name) = tree
            .as_ref()
            .map(|_| "Selection".to_string())
            .or_else(|| header("X-Drop-Name").and_then(filename))
        else {
            return reply(
                s,
                "400 Bad Request",
                "Please rename the file and try again.",
            );
        };
        return match offer::start(
            peer,
            token,
            name,
            size,
            if tree.is_none() {
                header("X-Batch")
            } else {
                None
            },
            tree,
        ) {
            Ok(Some(id)) => reply(s, "201 Created", &id),
            Ok(None) => reply(
                s,
                "409 Conflict",
                "Another file is waiting. Try again shortly.",
            ),
            Err(e) if e.kind() == io::ErrorKind::InvalidInput => {
                reply(s, "400 Invalid", "Invalid file list. Try fewer files.")
            }
            Err(e) => {
                eprintln!("Popup failed: {e}");
                reply(s, "500 Error", "Could not open the laptop popup.")
            }
        };
    }
    let id = &path["/upload/".len()..];
    let offer::Upload {
        name,
        dir,
        tree,
        last,
    } = match offer::check(peer, token, &path["/upload/".len()..], Some(size)) {
        Ok(name) => name,
        Err(reason) => return reply(s, "409 Conflict", reason),
    };
    let mut staged = clipboard::Receipt::new(id, &dir, last);
    if header("Expect") == Some("100-continue") {
        s.write_all(b"HTTP/1.1 100 Continue\r\n\r\n")?
    }
    let _active = transfer::Active::new();
    s.set_read_timeout(Some(Duration::from_secs(90)))?;
    let body = buf[end..used].chain(&mut *s);
    let result = if let Some(items) = tree {
        tree::receive(body, &dir, items)
    } else {
        save(body, size, &dir, &name)
    };
    match result {
        Ok(saved) => {
            staged.complete()?;
            hub::record("Received", &saved, size);
            println!("Received {saved} ({size} bytes)");
            reply(s, "201 Created", &saved)
        }
        Err(e) => {
            eprintln!("Upload failed: {e}");
            reply(
                s,
                "500 Upload Failed",
                "Could not save the file. Check the laptop.",
            )
        }
    }
}

fn filename(encoded: &str) -> Option<String> {
    let name = percent_decode_str(encoded).decode_utf8().ok()?;
    valid_leaf(&name).then(|| name.into_owned())
}
fn valid_leaf(name: &str) -> bool {
    let stem = name
        .split('.')
        .next()
        .unwrap_or_default()
        .trim()
        .to_uppercase();
    !(name.is_empty()
        || name == "."
        || name == ".."
        || name.len() > 255
        || name.ends_with([' ', '.'])
        || name.chars().any(|c| {
            c.is_control()
                || matches!(c,'\u{2028}'..='\u{202e}'|'\u{2066}'..='\u{2069}')
                || r#"\/:*?"<>|"#.contains(c)
        })
        || matches!(
            stem.as_str(),
            "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$"
        )
        || (stem.starts_with("COM") || stem.starts_with("LPT"))
            && stem.chars().count() == 4
            && stem.ends_with(char::is_numeric))
}

fn save(mut body: impl Read, size: u64, dir: &Path, name: &str) -> io::Result<String> {
    let tmp = dir.join(format!(
        "{:016x}.part",
        getrandom::u64().map_err(io::Error::other)?
    ));
    let mut file = File::create_new(&tmp)?;
    let result = (|| {
        transfer::copy(&mut body, &mut file, size)?;
        file.sync_all()?;
        drop(file);
        let (stem, ext) = name.rfind('.').map_or((name, ""), |i| name.split_at(i));
        // Publish only completed data, without replacing a concurrent upload.
        for i in 0..10000 {
            let candidate = if i == 0 {
                name.to_owned()
            } else {
                format!("{stem} ({i}){ext}")
            };
            match publish(&tmp, &dir.join(&candidate)) {
                Ok(()) => return Ok(candidate),
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
                Err(e) => return Err(e),
            }
        }
        Err(io::Error::other("Too many duplicates"))
    })();
    if let Err(e) = fs::remove_file(tmp)
        && e.kind() != io::ErrorKind::NotFound
    {
        eprintln!("Could not remove partial file: {e}")
    }
    result
}

#[cfg(windows)]
fn publish(from: &Path, to: &Path) -> io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::MoveFileW;
    let wide = |path: &Path| {
        path.as_os_str()
            .encode_wide()
            .chain([0])
            .collect::<Vec<_>>()
    };
    let (src, dst) = (wide(from), wide(to));
    // SAFETY: Both buffers remain valid and NUL-terminated during the call.
    // MoveFileW fails if the destination exists, including on exFAT.
    if unsafe { MoveFileW(src.as_ptr(), dst.as_ptr()) } == 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

#[cfg(not(windows))]
fn publish(from: &Path, to: &Path) -> io::Result<()> {
    fs::hard_link(from, to)
}
