use super::*;
use serde_json::{Value, json};
use std::{
    process::Command,
    sync::{Mutex, OnceLock},
    time::Instant,
};
use winreg::{RegKey, enums::*};

struct Out {
    id: String,
    token: String,
    files: Vec<Part>,
    expires: Instant,
}
struct Part {
    path: PathBuf,
    name: String,
    size: u64,
    modified: Option<std::time::SystemTime>,
}
impl Out {
    fn total(&self) -> u64 {
        self.files.iter().map(|f| f.size).sum()
    }
    fn batch(&self) -> bool {
        self.files.len() > 1 || self.files[0].name.ends_with('/')
    }
    fn summary(&self) -> Value {
        let count = self.files.len();
        let name = if !self.batch() {
            self.files[0].name.clone()
        } else {
            format!("Drop1-{}-files-{}.zip", count, &self.id[..6])
        };
        json!({"name":name,"count":count,"folders":self.files.iter().filter(|p|p.name.ends_with('/')).count(),"size":self.total()})
    }
    fn offer(&self) -> Value {
        let mut data = json!({"id":self.id,"file":self.summary()});
        if self.batch() {
            data["files"] = Value::Array(
                self.files
                    .iter()
                    .take(6)
                    .map(|f| json!({"name":f.name,"size":f.size}))
                    .collect(),
            );
        }
        data
    }
}
struct Ticket {
    key: String,
    peer: std::net::IpAddr,
    token: String,
    expires: Instant,
}
struct Hub {
    dashboard_addr: std::net::SocketAddr,
    tickets: Vec<Ticket>,
    lan: Option<Ipv4Addr>,
    seen: std::collections::HashMap<String, Instant>,
    url: String,
    key: String,
    pin: String,
    since: Instant,
    settings: Value,
    out: Vec<Out>,
    staged: Vec<PathBuf>,
}
static HUB: OnceLock<Mutex<Hub>> = OnceLock::new();
fn hub() -> std::sync::MutexGuard<'static, Hub> {
    HUB.get().unwrap().lock().unwrap()
}
fn random() -> String {
    let mut bytes = [0; 16];
    getrandom::fill(&mut bytes).unwrap();
    format!("{:032x}", u128::from_le_bytes(bytes))
}
fn root() -> PathBuf {
    PathBuf::from(env::var_os("USERPROFILE").unwrap()).join("AppData/Local/Drop1")
}
pub fn stage(paths: Vec<PathBuf>, route: Option<String>) -> io::Result<usize> {
    fs::create_dir_all(root())?;
    let id = (getrandom::u64().map_err(io::Error::other)? as usize) | 1;
    let mut f = File::create_new(root().join(format!("send-{id}.json")))?;
    f.write_all(&serde_json::to_vec(&json!({"paths":paths,"route":route}))?)?;
    Ok(id)
}
fn metadata(p: &Path) -> io::Result<fs::Metadata> {
    use std::os::windows::fs::MetadataExt;
    let m = p.symlink_metadata()?;
    if m.file_attributes() & 0x400 != 0 || !(m.is_dir() || m.is_file()) {
        return Err(io::Error::other(
            "Select local files and folders without links or junctions.",
        ));
    }
    Ok(m)
}
fn collect(path: PathBuf, name: String, files: &mut Vec<Part>, depth: usize) -> io::Result<()> {
    let meta = metadata(&path)?;
    let dir = meta.is_dir();
    let name = if dir { format!("{name}/") } else { name };
    if files.len() >= MAX_ITEMS || depth > 64 || name.len() > 2048 || name.contains('\\') {
        return Err(io::Error::other(
            "Selection exceeds 8192 entries, 64 levels or 2048 bytes per path.",
        ));
    }
    files.push(Part {
        path: path.clone(),
        name: name.clone(),
        size: if dir { 0 } else { meta.len() },
        modified: meta.modified().ok(),
    });
    if dir {
        for entry in path.read_dir()? {
            let child = entry?;
            let leaf = child
                .file_name()
                .into_string()
                .map_err(|_| io::Error::other("Invalid filename"))?;
            collect(child.path(), format!("{name}{leaf}"), files, depth + 1)?;
        }
    }
    Ok(())
}
fn enqueue(token: &str, paths: Vec<PathBuf>) -> io::Result<()> {
    if paths.is_empty() || paths.len() > 256 {
        return Err(io::Error::other("Select 1 to 256 files or folders."));
    }
    let mut files = Vec::new();
    let mut names = std::collections::HashSet::new();
    for path in paths {
        let original = path
            .file_name()
            .and_then(|v| v.to_str())
            .ok_or_else(|| io::Error::other("Choose a named file or folder."))?;
        let (stem, ext) = if path.is_dir() {
            (original, "")
        } else {
            original
                .rfind('.')
                .map_or((original, ""), |i| original.split_at(i))
        };
        let mut name = original.to_owned();
        let mut i = 2;
        while !names.insert(name.to_lowercase()) {
            name = format!("{stem} ({i}){ext}");
            i += 1;
        }
        collect(path, name, &mut files, 1)?;
    }
    files
        .iter()
        .try_fold(0i64, |n, f| n.checked_add(i64::try_from(f.size).ok()?))
        .ok_or_else(|| io::Error::other("Selection size overflow"))?;
    let mut h = hub();
    if h.settings["devices"].get(token).is_none() {
        return Err(io::Error::other("Device removed"));
    }
    h.out.retain(|o| o.expires > Instant::now());
    h.out.push(Out {
        id: random(),
        token: token.into(),
        files,
        expires: Instant::now() + Duration::from_secs(600),
    });
    Ok(())
}
pub fn explorer(id: usize) -> io::Result<bool> {
    let path = root().join(format!("send-{id}.json"));
    let data: Value = serde_json::from_slice(&fs::read(&path)?)?;
    let files: Vec<PathBuf> = serde_json::from_value(if data.is_array() {
        data.clone()
    } else {
        data["paths"].clone()
    })?;
    fs::remove_file(path)?;
    let mut h = hub();
    let devices = h.settings["devices"].as_object().unwrap();
    let target = if let Some(route) = data["route"].as_str() {
        let key = h.settings["routes"]
            .as_object()
            .and_then(|rs| rs.iter().find(|(_, v)| *v == route).map(|(k, _)| k.clone()));
        if key.is_none() {
            return Err(io::Error::other("This device was removed. Choose again."));
        }
        key
    } else {
        h.settings["preferred"]
            .as_str()
            .filter(|t| devices.contains_key(*t))
            .or_else(|| {
                if devices.len() == 1 && h.settings.get("preferred").is_none() {
                    devices.keys().next().map(String::as_str)
                } else {
                    None
                }
            })
            .map(str::to_owned)
    };
    if let Some(key) = target {
        let name = h.settings["devices"][&key]
            .as_str()
            .unwrap_or("phone")
            .to_owned();
        drop(h);
        enqueue(&key, files)?;
        ui::notify("Waiting for approval", &name);
        return Ok(true);
    }
    h.staged.extend(files);
    Ok(false)
}
fn revoke(h: &mut Hub, t: &str) {
    h.tickets.retain(|s| s.token != t);
    h.seen.remove(t);
    h.settings["devices"].as_object_mut().unwrap().remove(t);
    if h.settings["preferred"] == t {
        h.settings["preferred"] = Value::Null;
    }
    if let Some(ids) = h.settings["installs"].as_object_mut() {
        ids.retain(|_, v| v != t)
    }
    if let Some(r) = h.settings["routes"].as_object_mut() {
        r.remove(t);
    }
    h.out.retain(|o| o.token != t);
}
pub fn init(
    ip: Ipv4Addr,
    pin: &str,
    dir: &Path,
    dashboard_addr: std::net::SocketAddr,
) -> io::Result<()> {
    fs::create_dir_all(root())?;
    let mut settings = match fs::read(root().join("settings.json")) {
        Ok(b) => serde_json::from_slice(&b)?,
        Err(e) if e.kind() == io::ErrorKind::NotFound => {
            json!({"folder":dir,"devices":{},"history":[]})
        }
        Err(e) => return Err(e),
    };
    for key in settings["devices"]
        .as_object()
        .unwrap()
        .keys()
        .cloned()
        .collect::<Vec<_>>()
    {
        if settings["routes"][&key].is_null() {
            settings["routes"][&key] = json!(random());
        }
    }
    if settings["lanId"].is_null() {
        settings["lanId"] = json!(&random()[..16]);
    }
    if settings["computer"].is_null() {
        settings["computer"] = json!(env::var("COMPUTERNAME").unwrap_or("Laptop".into()));
    }
    HUB.set(Mutex::new(Hub {
        dashboard_addr,
        tickets: vec![],
        lan: (!ip.is_unspecified()).then_some(ip),
        seen: Default::default(),
        url: if ip.is_unspecified() {
            String::new()
        } else {
            format!("http://{ip}:8787")
        },
        key: random(),
        pin: pin.into(),
        since: Instant::now(),
        settings,
        out: vec![],
        staged: vec![],
    }))
    .ok();
    persist(&hub())
}
pub fn lan_id() -> String {
    hub().settings["lanId"].as_str().unwrap().to_owned()
}
pub fn dashboard() -> String {
    let h = hub();
    format!("http://{}/admin#{}", h.dashboard_addr, h.key)
}
pub fn folder() -> PathBuf {
    hub().settings["folder"].as_str().unwrap().into()
}
fn persist(h: &Hub) -> io::Result<()> {
    let p = root().join("settings.tmp");
    fs::write(&p, serde_json::to_vec(&h.settings)?)?;
    fs::rename(p, root().join("settings.json"))?;
    Ok(())
}
pub fn size(z: u64) -> String {
    if z >= 1073741824 {
        format!("{:.2} GiB", z as f64 / 1073741824.)
    } else if z >= 1048576 {
        format!("{:.2} MiB", z as f64 / 1048576.)
    } else if z >= 1024 {
        format!("{:.1} KiB", z as f64 / 1024.)
    } else {
        format!("{z} B")
    }
}
pub fn record(action: &str, name: &str, z: u64) {
    let mut h = hub();
    let list = h.settings["history"].as_array_mut().unwrap();
    list.insert(
        0,
        json!([
            action,
            name,
            size(z),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_secs()
        ]),
    );
    list.truncate(50);
    let _ = persist(&h);
    drop(h);
    ui::notify(action, name)
}
pub fn authorized(t: &str) -> bool {
    let h = hub();
    h.settings["devices"].get(t).is_some()
}
fn integration(kind: &str, enable: Option<bool>) -> io::Result<bool> {
    let user = RegKey::predef(HKEY_CURRENT_USER);
    let exe = env::current_exe()?;
    if kind == "boot" {
        let path = r"Software\Microsoft\Windows\CurrentVersion\Run";
        if let Some(on) = enable {
            let (k, _) = user.create_subkey(path)?;
            if on {
                k.set_value("Drop1", &format!("\"{}\" --background", exe.display()))?
            } else {
                k.delete_value("Drop1")?
            }
        }
        return Ok(user
            .open_subkey(path)
            .and_then(|k| k.get_value::<String, _>("Drop1"))
            .is_ok());
    }
    let old = r"Software\Classes\*\shell\Drop1Transfer";
    let path = r"Software\Classes\AllFilesystemObjects\shell\Drop1Transfer";
    if let Some(on) = enable {
        if on {
            write_menu(&hub())?
        } else {
            let menu = user.open_subkey(path)?;
            let classes = user.create_subkey(r"Software\Classes\CLSID")?.0;
            cleanup(&menu, &classes, &[])?;
            drop(menu);
            user.delete_subkey_all(path)?
        }
    }
    Ok(user.open_subkey(path).is_ok() || user.open_subkey(old).is_ok())
}
fn write_menu(h: &Hub) -> io::Result<()> {
    let user = RegKey::predef(HKEY_CURRENT_USER);
    let (root, _) =
        user.create_subkey(r"Software\Classes\AllFilesystemObjects\shell\Drop1Transfer")?;
    let classes = user.create_subkey(r"Software\Classes\CLSID")?.0;
    write_entries(&root, &h.settings, &classes)?;
    let legacy = r"Software\Classes\*\shell\Drop1Transfer";
    if user.open_subkey(legacy).is_ok() {
        user.delete_subkey_all(legacy)?;
    }
    Ok(())
}

fn class_name(route: &str) -> String {
    format!("{{{:?}}}", crate::selection::class(route))
}
fn cleanup(root: &RegKey, classes: &RegKey, keep: &[String]) -> io::Result<()> {
    let previous: Vec<String> = root.get_value("Drop1Routes").unwrap_or_default();
    for route in previous {
        if keep.contains(&route) {
            continue;
        }
        let id = class_name(&route);
        if let Ok(k) = classes.open_subkey(&id)
            && k.get_value::<String, _>("")
                .is_ok_and(|s| s == "Drop1 file selection")
        {
            drop(k);
            classes.delete_subkey_all(id)?;
        }
    }
    Ok(())
}
fn register(entry: &RegKey, classes: &RegKey, route: &str, exe: &str) -> io::Result<()> {
    let id = class_name(route);
    let class = classes.create_subkey(&id)?.0;
    class.set_value("", &"Drop1 file selection")?;
    class
        .create_subkey("LocalServer32")?
        .0
        .set_value("", &format!("\"{exe}\" --selection {route}"))?;
    entry.set_value("MultiSelectModel", &"Player")?;
    let _ = entry.delete_subkey_all("command");
    entry
        .create_subkey("DropTarget")?
        .0
        .set_value("CLSID", &id)?;
    Ok(())
}
fn write_entries(root: &RegKey, settings: &Value, classes: &RegKey) -> io::Result<()> {
    let exe = env::current_exe()?.display().to_string();
    root.set_value("", &"Send with Drop1")?;
    root.set_value("MUIVerb", &"Send with Drop1")?;
    root.set_value("Icon", &exe)?;
    root.set_value("MultiSelectModel", &"Player")?;
    let mut keep = Vec::<String>::new();
    let devices = settings["devices"].as_object().unwrap();
    if devices.len() < 2 {
        let _ = root.delete_value("SubCommands");
        let _ = root.delete_subkey_all("shell");
        register(root, classes, "default", &exe)?;
        keep.push("default".into());
    } else {
        let _ = root.delete_subkey_all("command");
        let _ = root.delete_subkey_all("DropTarget");
        root.set_value("SubCommands", &"")?;
        let (menu, _) = root.create_subkey("shell")?;
        let routes = &settings["routes"];
        for name in menu.enum_keys().flatten().collect::<Vec<_>>() {
            if !devices.keys().any(|k| routes[k] == name) {
                menu.delete_subkey_all(name)?;
            }
        }
        for (key, label) in devices {
            let route = routes[key].as_str().unwrap();
            let (entry, _) = menu.create_subkey(route)?;
            entry.set_value("MUIVerb", &label.as_str().unwrap().replace('&', "&&"))?;
            register(&entry, classes, route, &exe)?;
            keep.push(route.into());
        }
    }
    cleanup(root, classes, &keep)?;
    root.set_value("Drop1Routes", &keep)?;
    Ok(())
}
#[test]
fn named_menu() -> io::Result<()> {
    let user = RegKey::predef(HKEY_CURRENT_USER);
    let path = format!("Software\\Drop1Test-{}", random());
    let (root, _) = user.create_subkey(&path)?;
    let result = (|| -> io::Result<()> {
        let classes = root.create_subkey("TestClasses")?.0;
        let mut settings = json!({"devices":{"first":"Home","second":"Work"},"routes":{"first":"alpha","second":"beta"}});
        write_entries(&root, &settings, &classes)?;
        let menu = root.open_subkey("shell")?;
        assert_eq!(menu.enum_keys().count(), 2);
        let entry = menu.open_subkey("beta")?;
        assert_eq!(entry.get_value::<String, _>("MUIVerb")?, "Work");
        assert_eq!(entry.get_value::<String, _>("MultiSelectModel")?, "Player");
        let id = entry
            .open_subkey("DropTarget")?
            .get_value::<String, _>("CLSID")?;
        assert_eq!(id, class_name("beta"));
        assert_eq!(id.len(), 38);
        assert!(
            classes
                .open_subkey(&id)?
                .open_subkey("LocalServer32")?
                .get_value::<String, _>("")?
                .ends_with("--selection beta")
        );
        drop(entry);
        drop(menu);
        settings["devices"]
            .as_object_mut()
            .unwrap()
            .remove("second");
        write_entries(&root, &settings, &classes)?;
        assert!(root.open_subkey("shell").is_err());
        assert!(classes.open_subkey(id).is_err());
        assert_eq!(
            root.open_subkey("DropTarget")?
                .get_value::<String, _>("CLSID")?,
            class_name("default")
        );
        cleanup(&root, &classes, &[])?;
        assert_eq!(classes.enum_keys().count(), 0);
        Ok(())
    })();
    drop(root);
    user.delete_subkey_all(path)?;
    result
}
fn sync_devices(h: &Hub) -> io::Result<()> {
    persist(h)?;
    if !h.url.starts_with("http://127.") && integration("menu", None)? {
        write_menu(h)?
    }
    Ok(())
}
pub fn device_name(t: &str) -> String {
    hub().settings["devices"][t]
        .as_str()
        .unwrap_or("Phone")
        .to_owned()
}
fn named(s: &str) -> String {
    percent_decode_str(s)
        .decode_utf8_lossy()
        .chars()
        .filter(|c| !c.is_control())
        .take(32)
        .collect::<String>()
        .trim()
        .to_owned()
}
fn unique(h: &Hub, base: &str, key: &str) -> String {
    let mut label = base.to_owned();
    let mut n = 2;
    while h.settings["devices"]
        .as_object()
        .unwrap()
        .iter()
        .any(|(k, v)| k != key && v.as_str().is_some_and(|s| s.eq_ignore_ascii_case(&label)))
    {
        label = format!("{base} ({n})");
        n += 1;
    }
    label
}
fn info(p: &Path) -> Value {
    json!({"name":p.file_name().unwrap_or_default().to_string_lossy(),"folder":p.is_dir(),"size":p.metadata().map(|m|m.len()).unwrap_or(0)})
}
// Preserve existing opt-ins when the user starts a newer binary from another directory.
pub fn refresh_shortcuts() -> io::Result<()> {
    if integration("menu", None)? {
        write_menu(&hub())?;
    }
    let user = RegKey::predef(HKEY_CURRENT_USER);
    for (kind, path, name, flag) in [
        (
            "menu",
            r"Software\Classes\AllFilesystemObjects\shell\Drop1Transfer\command",
            "",
            "--send \"%1\"",
        ),
        (
            "boot",
            r"Software\Microsoft\Windows\CurrentVersion\Run",
            "Drop1",
            "--background",
        ),
    ] {
        if let Ok(old) = user
            .open_subkey(path)
            .and_then(|k| k.get_value::<String, _>(name))
            && old.ends_with(&format!("drop1.exe\" {flag}"))
            && old != format!("\"{}\" {flag}", env::current_exe()?.display())
        {
            integration(kind, Some(true))?;
        }
    }
    Ok(())
}
pub fn start_direct(token: &str) -> io::Result<()> {
    if hub().settings["devices"].get(token).is_none() {
        return Err(io::Error::other("Pair first"));
    }
    crate::direct::start(token, sign(token, "drop1-wifi-direct-v19"))
}
fn admin(action: &str, value: &str) -> io::Result<Value> {
    if action == "update_check" {
        let _ = crate::update::check(true)?;
    }
    if action == "update_install" {
        crate::update::install_async();
    }
    if action == "boot" || action == "menu" {
        integration(action, Some(value == "on"))?;
    }
    if action == "open" {
        Command::new("explorer.exe").arg(folder()).spawn()?;
    }
    if matches!(action, "pick" | "trees" | "folder") {
        let output = Command::new(env::current_exe()?)
            .arg(if action == "pick" {
                "--pick"
            } else if action == "trees" {
                "--trees"
            } else {
                "--folder"
            })
            .output()?;
        let value = String::from_utf8_lossy(&output.stdout);
        if !value.trim().is_empty() {
            let mut h = hub();
            if action == "pick" || action == "trees" {
                h.staged
                    .extend(serde_json::from_str::<Vec<PathBuf>>(value.trim())?)
            } else {
                h.settings["folder"] = json!(value.trim());
                persist(&h)?
            }
        }
    }
    let mut h = hub();
    let selection = root().join("selection.json");
    if let Ok(data) = fs::read(&selection) {
        h.staged = serde_json::from_slice(&data)?;
        fs::remove_file(selection)?
    }
    match action {
        "computer" if !named(value).is_empty() => {
            h.settings["computer"] = json!(named(value));
            persist(&h)?
        }
        "rename" => {
            if let Some((key, name)) = value.split_once(':')
                && h.settings["devices"].get(key).is_some()
                && !named(name).is_empty()
            {
                h.settings["devices"][key] = json!(unique(&h, &named(name), key));
                sync_devices(&h)?;
            }
        }
        "prefer" if h.settings["devices"].get(value).is_some() => {
            h.settings["preferred"] = json!(value);
            persist(&h)?
        }
        "direct" => {
            drop(h);
            start_direct(value)?;
            h = hub();
        }
        "clear" => h.staged.clear(),
        "renew" => {
            h.pin = format!("{:08}", getrandom::u32().unwrap() % 100000000);
            h.since = Instant::now()
        }
        "remove" => {
            revoke(&mut h, value);
            sync_devices(&h)?
        }
        "cancel" => h.out.retain(|o| o.id != value),
        "send" if h.settings["devices"].get(value).is_some() => {
            let files = std::mem::take(&mut h.staged);
            drop(h);
            enqueue(value, files)?;
            h = hub();
        }
        _ => {}
    }
    h.out.retain(|o| o.expires > Instant::now());
    let pin = if h.lan.is_some() && h.since.elapsed().as_secs() < 300 {
        &h.pin
    } else {
        ""
    };
    let qr = qrcode::QrCode::new(format!("{}/#{}", h.url, pin))
        .unwrap()
        .render::<qrcode::render::svg::Color>()
        .build();
    Ok(
        json!({"online":h.seen.iter().filter(|(_,at)|at.elapsed().as_secs()<16).map(|(key,_)|key).collect::<Vec<_>>(),"url":h.url,"settings":h.settings,"pin":pin,"qr":qr,"menu":integration("menu",None)?,"boot":integration("boot",None)?,"update":crate::update::status(),
 "files":h.staged.iter().map(|p|info(p)).collect::<Vec<_>>(),"out":h.out.iter().map(|o|json!([o.id,o.summary(),h.settings["devices"][&o.token]])).collect::<Vec<_>>()}),
    )
}

pub fn route(
    s: &mut TcpStream,
    method: &str,
    path: &str,
    t: &str,
    device: &str,
    value: &str,
) -> io::Result<()> {
    if path == "/logo" {
        let data = include_bytes!("../asset/d384.png");
        write!(
            s,
            "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            data.len()
        )?;
        return s.write_all(data);
    }
    if path.starts_with("/admin") {
        if !s.peer_addr()?.ip().is_loopback() {
            return reply(s, "403 Forbidden", "Laptop only");
        }
        if path == "/admin" && method == "GET" {
            return reply(s, "200 OK", include_str!("admin.html"));
        }
        if method != "POST" || hub().key != t {
            return reply(s, "403 Forbidden", "Open Drop1 from the tray.");
        }
        return match admin(path.strip_prefix("/admin/").unwrap_or(""), value) {
            Ok(data) => reply(s, "200 OK", &data.to_string()),
            Err(e) => reply(s, "500 Error", &e.to_string()),
        };
    }
    if path == "/pair" && method == "POST" {
        let mut h = hub();
        if !t.is_empty() && h.pin == t && h.since.elapsed().as_secs() < 300 {
            let key = random();
            let label = named(device);
            if value.len() == 32 && value.bytes().all(|b| b.is_ascii_hexdigit()) {
                if let Some(old) = h.settings["installs"][value].as_str().map(str::to_owned) {
                    let preferred = h.settings["preferred"] == old;
                    revoke(&mut h, &old);
                    if preferred {
                        h.settings["preferred"] = json!(key)
                    }
                }
                h.settings["installs"][value] = json!(key);
            }
            let label = unique(&h, if label.is_empty() { "Phone" } else { &label }, &key);
            h.settings["devices"][&key] = json!(label);
            h.settings["routes"][&key] = json!(random());
            h.pin.clear();
            sync_devices(&h)?;
            drop(h);
            ui::notify("Device paired", &label);
            return reply(s, "201 Created", &key);
        }
        drop(h);
        thread::sleep(Duration::from_millis(600));
        return reply(
            s,
            "403 Forbidden",
            "Generate a new pairing code on the laptop.",
        );
    }
    let mut h = hub();
    if h.settings["devices"].get(t).is_none() {
        return reply(s, "403 Forbidden", "Pair again with your laptop.");
    }
    h.out.retain(|o| o.expires > Instant::now());
    if path == "/unpair" && method == "POST" {
        revoke(&mut h, t);
        sync_devices(&h)?;
        return reply(s, "200 OK", "removed");
    }
    if path == "/name" {
        return reply(
            s,
            "200 OK",
            h.settings["computer"].as_str().unwrap_or("Laptop"),
        );
    }
    if path == "/ping" {
        return reply(s, "200 OK", "ok");
    }
    if path == "/inbox" {
        h.seen.insert(t.to_owned(), Instant::now());
        // A paired 1.0 client can attach its new installation ID without a new PIN.
        if value.len() == 32
            && value.bytes().all(|b| b.is_ascii_hexdigit())
            && h.settings["installs"][value].is_null()
            && !h.settings["installs"]
                .as_object()
                .is_some_and(|m| m.values().any(|v| v == t))
        {
            h.settings["installs"][value] = json!(t);
            persist(&h)?;
        }
        let data = h
            .out
            .iter()
            .filter(|o| o.token == t)
            .map(|o| o.offer())
            .collect::<Vec<_>>();
        drop(h);
        return reply(s, "200 OK", &json!(data).to_string());
    }
    let Some(i) = h.out.iter().position(|o| {
        o.token == t
            && ((method == "GET" && path == format!("/get/{}", o.id))
                || (method == "POST" && path == format!("/reject/{}", o.id)))
    }) else {
        return reply(s, "404 Missing", "Offer expired");
    };
    let item = h.out.remove(i);
    drop(h);
    let summary = item.summary();
    let name = summary["name"].as_str().unwrap();
    if method == "POST" {
        record("Declined", name, 0);
        return reply(s, "200 OK", "ok");
    }
    let _active = transfer::Active::new();
    s.set_write_timeout(Some(Duration::from_secs(90)))?;
    for part in &item.files {
        let Ok(meta) = metadata(&part.path) else {
            return reply(s, "404 Missing", "File unavailable");
        };
        if meta.is_dir() != part.name.ends_with('/')
            || (meta.is_file() && meta.len() != part.size)
            || meta.modified().ok() != part.modified
        {
            return reply(s, "409 Changed", "Selection changed. Send again.");
        }
    }
    let total = item.total();
    let copy = |part: &Part, out: &mut dyn Write| -> io::Result<()> {
        if !part.name.ends_with('/') {
            let mut f = File::open(&part.path)?;
            let m = f.metadata()?;
            if m.len() != part.size || m.modified().ok() != part.modified {
                return Err(io::Error::other("Selection changed"));
            }
            transfer::copy(&mut f, out, part.size)?;
        }
        Ok(())
    };
    if !item.batch() {
        write!(
            s,
            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {total}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        )?;
        copy(&item.files[0], s)?;
        record("Sent", name, total);
    } else {
        let mut output = io::BufWriter::with_capacity(65536, s);
        if value == "stream16" {
            // Each UTF-8 relative path and 64-bit length is followed by exactly that many bytes.
            let length = item
                .files
                .iter()
                .map(|p| 12 + p.name.len() as u64)
                .sum::<u64>()
                + total;
            write!(
                output,
                "HTTP/1.1 200 OK\r\nContent-Type: application/x-drop1\r\nContent-Length: {length}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            )?;
            for part in &item.files {
                output.write_all(&(part.name.len() as u32).to_be_bytes())?;
                output.write_all(part.name.as_bytes())?;
                output.write_all(&part.size.to_be_bytes())?;
                copy(part, &mut output)?;
            }
        } else {
            write!(
                output,
                "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Disposition: attachment; filename=\"{name}\"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            )?;
            let mut archive = zip::ZipWriter::new_stream(&mut output);
            for part in &item.files {
                let options = zip::write::SimpleFileOptions::default()
                    .compression_method(zip::CompressionMethod::Deflated)
                    .compression_level(Some(1))
                    .large_file(part.size >= 0xff000000);
                if part.name.ends_with('/') {
                    archive.add_directory(&part.name, options)?;
                } else {
                    archive.start_file(&part.name, options)?;
                    copy(part, &mut archive)?;
                }
            }
            archive.finish()?;
        }
        output.flush()?;
        record("Sent", &format!("{} items", item.files.len()), total);
    }
    Ok(())
}
pub fn network(ip: Option<Ipv4Addr>) {
    let mut h = hub();
    if h.lan != ip {
        h.lan = ip;
        h.url = ip.map_or_else(String::new, |a| format!("http://{a}:8787"));
        h.seen.clear();
        h.tickets.clear();
    }
}
pub fn on_lan(local: std::net::IpAddr, peer: std::net::IpAddr) -> bool {
    if local.is_loopback() {
        return peer.is_loopback();
    }
    matches!((local,peer),(std::net::IpAddr::V4(ip),std::net::IpAddr::V4(src)) if ip.is_private()&&src.is_private()&&Some(ip)==hub().lan)
}
fn mac(token: &str, message: &str) -> hmac::Hmac<sha2::Sha256> {
    use hmac::Mac;
    let mut h = hmac::Hmac::<sha2::Sha256>::new_from_slice(token.as_bytes()).unwrap();
    h.update(message.as_bytes());
    h
}
fn sign(token: &str, message: &str) -> String {
    use hmac::Mac;
    format!("{:x}", mac(token, message).finalize().into_bytes())
}
// Answer only paired clients. Bind the proof to the network destination and both nonces.
pub fn verify(s: &mut TcpStream, nonce: &str, proof: &str) -> io::Result<()> {
    use hmac::Mac;
    if nonce.len() != 32
        || proof.len() != 64
        || !nonce
            .bytes()
            .chain(proof.bytes())
            .all(|b| b.is_ascii_hexdigit())
    {
        return reply(s, "400 Invalid", "Invalid request");
    }
    let mut bytes = [0; 32];
    for (i, b) in bytes.iter_mut().enumerate() {
        *b = u8::from_str_radix(&proof[i * 2..i * 2 + 2], 16).unwrap();
    }
    let endpoint = s.local_addr()?.ip();
    let challenge = format!("drop1-client|{endpoint}|{nonce}");
    let mut h = hub();
    let Some(token) = h.settings["devices"]
        .as_object()
        .unwrap()
        .keys()
        .find(|k| mac(k, &challenge).verify_slice(&bytes).is_ok())
        .cloned()
    else {
        drop(h);
        return reply(s, "403 Forbidden", "Unknown device");
    };
    let fresh = random();
    let transcript = format!("{endpoint}|{nonce}|{fresh}");
    let key = sign(&token, &format!("drop1-session|{transcript}"));
    let signature = sign(&token, &format!("drop1-host|{transcript}"));
    h.tickets.retain(|ticket| ticket.expires > Instant::now());
    if h.tickets.len() >= 128 {
        h.tickets.remove(0);
    }
    h.tickets.push(Ticket {
        key,
        peer: s.peer_addr()?.ip(),
        token,
        expires: Instant::now() + Duration::from_secs(180),
    });
    drop(h);
    reply(s, "200 OK", &format!("{fresh}:{signature}"))
}
pub fn session(key: &str, peer: std::net::IpAddr) -> Option<String> {
    if key.len() != 64 {
        return None;
    }
    hub()
        .tickets
        .iter()
        .find(|s| s.peer == peer && s.key == key && s.expires > Instant::now())
        .map(|s| s.token.clone())
}
