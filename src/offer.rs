use std::{
    io,
    net::IpAddr,
    process::{Command, Stdio},
    sync::Mutex,
    thread,
    time::{Duration, Instant},
};

#[derive(PartialEq, Clone, Copy)]
enum State {
    Pending,
    Accepted,
    Rejected,
}

pub type Manifest = Vec<(String, u64)>;
#[derive(Debug)]
pub struct Upload {
    pub last: bool,
    pub name: String,
    pub dir: std::path::PathBuf,
    pub tree: Option<Manifest>,
}
struct Offer {
    tree: Option<Manifest>,
    id: String,
    peer: IpAddr,
    token: String,
    files: std::collections::VecDeque<(String, u64)>,
    dir: std::path::PathBuf,
    state: State,
    deadline: Instant,
}

static CURRENT: Mutex<Option<Offer>> = Mutex::new(None);

pub fn start(
    peer: IpAddr,
    token: &str,
    name: String,
    size: u64,
    batch: Option<&str>,
    tree: Option<Manifest>,
) -> io::Result<Option<String>> {
    let mut slot = CURRENT.lock().unwrap();
    if slot
        .as_ref()
        .is_some_and(|o| o.state != State::Rejected && Instant::now() < o.deadline)
    {
        return Ok(None);
    }
    let mut bytes = [0u8; 16];
    getrandom::fill(&mut bytes).map_err(io::Error::other)?;
    let id = format!("{:032x}", u128::from_le_bytes(bytes));
    let deadline = Instant::now() + Duration::from_secs(90);
    let mut files = std::collections::VecDeque::from([(name, size)]);
    let invalid = || io::Error::from(io::ErrorKind::InvalidInput);
    if let Some(encoded) = batch {
        let more: Vec<(String, u64)> = serde_json::from_slice(
            &percent_encoding::percent_decode_str(encoded).collect::<Vec<_>>(),
        )
        .map_err(|_| invalid())?;
        if more.len() > 31 {
            return Err(invalid());
        }
        for (n, z) in more {
            if z > i64::MAX as u64 {
                return Err(invalid());
            }
            files.push_back((crate::filename(&n).ok_or_else(invalid)?, z));
        }
    }
    let list = tree.as_deref().unwrap_or_else(|| files.make_contiguous());
    let mut title = list
        .iter()
        .take(10)
        .map(|(n, z)| format!("{}    ·    {}", n, crate::hub::size(*z)))
        .collect::<Vec<_>>()
        .join("\r\n");
    if list.len() > 10 {
        title.push_str(&format!("\r\n+ {} more", list.len() - 10));
    }
    if tree.is_some() {
        title = format!(
            "{} items · {}\r\n{title}",
            list.len(),
            crate::hub::size(size)
        );
    }
    let single = list.len() == 1 && !list[0].0.ends_with('/');
    let dir = crate::hub::folder();
    let offer = Offer {
        id: id.clone(),
        peer,
        tree,
        files,
        dir,
        token: token.to_owned(),
        state: State::Pending,
        deadline,
    };
    let mut dialog = Command::new(std::env::current_exe()?)
        .arg("--prompt")
        .arg(title)
        .arg(&offer.dir)
        .arg(crate::hub::device_name(token))
        .arg(&id)
        .arg(if single { "file" } else { "batch" })
        .stdout(Stdio::piped())
        .stdin(Stdio::null())
        .spawn()?;
    *slot = Some(offer);
    let key = id.clone();
    thread::spawn(move || {
        let stage = crate::clipboard::root(&key);
        let mut accepted = loop {
            if stage.join("files").is_dir() && Instant::now() < deadline {
                if let Some(o) = CURRENT.lock().unwrap().as_mut().filter(|o| o.id == key) {
                    o.dir = stage.join("files");
                    o.state = State::Accepted;
                    o.deadline = Instant::now() + Duration::from_secs(90);
                }
                let _ = dialog.wait();
                return;
            }
            match dialog.try_wait() {
                Ok(Some(status)) => break status.success() && Instant::now() < deadline,
                Ok(None) if Instant::now() < deadline => thread::sleep(Duration::from_millis(100)),
                _ => {
                    let _ = dialog.kill();
                    let _ = dialog.wait();
                    break false;
                }
            }
        };
        let mut output = String::new();
        if accepted {
            use std::io::Read;
            accepted = dialog
                .stdout
                .take()
                .unwrap()
                .read_to_string(&mut output)
                .is_ok()
                && !output.trim().is_empty();
        }
        if let Some(o) = CURRENT.lock().unwrap().as_mut().filter(|o| o.id == key) {
            if accepted {
                o.dir = output.trim().into();
            }
            o.state = if accepted {
                State::Accepted
            } else {
                State::Rejected
            };
            o.deadline = Instant::now() + Duration::from_secs(60);
        }
    });
    Ok(Some(id))
}

// Consume approval under the same lock as the metadata checks.
pub fn check(
    peer: IpAddr,
    token: &str,
    id: &str,
    upload_size: Option<u64>,
) -> Result<Upload, &'static str> {
    let mut slot = CURRENT.lock().unwrap();
    let o = slot
        .as_mut()
        .filter(|o| o.id == id && o.token == token && o.peer == peer && Instant::now() < o.deadline)
        .ok_or("expired")?;
    match (o.state, upload_size) {
        (State::Pending, _) => Err("pending"),
        (State::Rejected, _) => Err("rejected"),
        (State::Accepted, None) => Err("accepted"),
        (State::Accepted, Some(n)) if n != o.files[0].1 => Err("size mismatch"),
        (State::Accepted, Some(_)) => {
            let (name, _) = o.files.pop_front().unwrap();
            let dir = o.dir.clone();
            let tree = o.tree.take();
            if o.files.is_empty() {
                *slot = None
            } else {
                o.deadline = Instant::now() + Duration::from_secs(300)
            }
            Ok(Upload {
                name,
                dir,
                tree,
                last: slot.is_none(),
            })
        }
    }
}
