use std::{
    io,
    sync::{Mutex, mpsc},
    thread,
    time::{Duration, Instant},
};
use windows::{
    Devices::WiFiDirect::{
        WiFiDirectAdvertisementPublisher as Publisher,
        WiFiDirectAdvertisementPublisherStatus as Status,
    },
    Security::Credentials::PasswordCredential,
    Win32::System::WinRT::{RO_INIT_MULTITHREADED, RoInitialize, RoUninitialize},
    core::HSTRING,
};

struct Group {
    owner: String,
    until: Instant,
    users: usize,
    ready: bool,
}
static GROUP: Mutex<Option<Group>> = Mutex::new(None);
const IDLE: Duration = Duration::from_secs(45);
pub struct Lease;
impl Drop for Lease {
    fn drop(&mut self) {
        if let Some(g) = GROUP.lock().unwrap().as_mut() {
            g.users -= 1;
        }
    }
}
pub fn acquire(token: &str) -> Option<Lease> {
    let mut guard = GROUP.lock().unwrap();
    let g = guard.as_mut().filter(|g| g.ready && g.owner == token)?;
    g.users += 1;
    g.until = Instant::now() + IDLE;
    Some(Lease)
}
pub fn active() -> bool {
    GROUP.lock().unwrap().as_ref().is_some_and(|g| g.ready)
}
pub fn finish(token: &str) {
    if let Some(g) = GROUP.lock().unwrap().as_mut().filter(|g| g.owner == token) {
        g.until = Instant::now() + Duration::from_secs(2);
    }
}
fn publish(key: &str) -> windows::core::Result<Publisher> {
    let p = Publisher::new()?;
    let ad = p.Advertisement()?;
    ad.SetIsAutonomousGroupOwnerEnabled(true)?;
    let legacy = ad.LegacySettings()?;
    legacy.SetIsEnabled(true)?;
    legacy.SetSsid(&HSTRING::from(format!(
        "DIRECT-{}-Drop1-{}",
        &key[..2],
        &key[2..12]
    )))?;
    let credential = PasswordCredential::new()?;
    credential.SetPassword(&HSTRING::from(&key[12..44]))?;
    legacy.SetPassphrase(&credential)?;
    p.Start()?;
    for _ in 0..30 {
        match p.Status()? {
            Status::Started => return Ok(p),
            Status::Aborted | Status::Stopped => break,
            _ => thread::sleep(Duration::from_millis(100)),
        }
    }
    let _ = p.Stop();
    Err(windows::core::Error::empty())
}
pub fn start(token: &str, key: String) -> io::Result<()> {
    let mut guard = GROUP.lock().unwrap();
    if let Some(g) = guard.as_mut() {
        if g.ready && g.owner == token {
            g.until = Instant::now() + IDLE;
            return Ok(());
        }
        return Err(io::Error::other("Wi-Fi Direct busy"));
    }
    *guard = Some(Group {
        owner: token.into(),
        users: 0,
        ready: false,
        until: Instant::now() + IDLE,
    });
    drop(guard);
    let (tx, rx) = mpsc::channel();
    // Stop is asynchronous. Keep the WinRT apartment alive across groups so
    // late driver callbacks never run against an unloaded WiFiDirect DLL.
    type Job = (String, mpsc::Sender<()>);
    static WORKER: std::sync::OnceLock<mpsc::Sender<Job>> = std::sync::OnceLock::new();
    let worker = WORKER.get_or_init(|| {
        let (jobs, queue) = mpsc::channel::<Job>();
        thread::spawn(move || {
            let initialized = unsafe { RoInitialize(RO_INIT_MULTITHREADED) }.is_ok();
            for (key, tx) in queue {
                if initialized && let Ok(p) = publish(&key) {
                    GROUP.lock().unwrap().as_mut().unwrap().ready = true;
                    let _ = tx.send(());
                    loop {
                        thread::sleep(Duration::from_secs(1));
                        let mut guard = GROUP.lock().unwrap();
                        let g = guard.as_mut().unwrap();
                        if g.users == 0
                            && (Instant::now() >= g.until
                                || p.Status().ok() != Some(Status::Started))
                        {
                            g.ready = false;
                            break;
                        }
                    }
                    let _ = p.Stop();
                    for _ in 0..20 {
                        if p.Status().ok() != Some(Status::Started) {
                            break;
                        }
                        thread::sleep(Duration::from_millis(50));
                    }
                }
                *GROUP.lock().unwrap() = None;
            }
            if initialized {
                unsafe { RoUninitialize() }
            }
        });
        jobs
    });
    if worker.send((key, tx)).is_err() {
        *GROUP.lock().unwrap() = None;
        return Err(io::Error::other("Direct host unavailable"));
    }
    rx.recv_timeout(Duration::from_secs(4))
        .map_err(|_| io::Error::other("Wi-Fi Direct unavailable"))
}
