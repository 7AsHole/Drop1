use std::{
    fs, io,
    os::windows::ffi::OsStrExt,
    path::{Path, PathBuf},
};
use windows_sys::Win32::{
    Foundation::{GlobalFree, HWND},
    System::{DataExchange::*, Memory::*},
};
pub fn root(id: &str) -> PathBuf {
    std::env::temp_dir().join("Drop1-clipboard").join(id)
}
pub struct Receipt {
    path: Option<PathBuf>,
    last: bool,
}
impl Receipt {
    pub fn new(id: &str, dir: &Path, last: bool) -> Self {
        let p = root(id);
        Self {
            path: (dir == p.join("files")).then_some(p),
            last,
        }
    }
    pub fn complete(&mut self) -> io::Result<()> {
        if self.last
            && let Some(p) = &self.path
        {
            fs::write(p.join("ready"), [])?;
        }
        self.path = None;
        Ok(())
    }
}
impl Drop for Receipt {
    fn drop(&mut self) {
        if let Some(p) = &self.path {
            let _ = fs::write(p.join("failed"), []);
        }
    }
}
pub fn cleanup() {
    let Ok(entries) = fs::read_dir(root("")) else {
        return;
    };
    for e in entries.flatten() {
        let n = e.file_name();
        let n = n.to_string_lossy();
        if n.len() == 32
            && n.bytes().all(|c| c.is_ascii_hexdigit())
            && e.metadata()
                .and_then(|m| m.modified())
                .is_ok_and(|t| t.elapsed().is_ok_and(|a| a.as_secs() > 86400))
        {
            let _ = fs::remove_dir_all(e.path());
        }
    }
}
pub fn entries(p: &Path) -> io::Result<Vec<PathBuf>> {
    fs::read_dir(p)?.map(|e| e.map(|d| d.path())).collect()
}
pub fn copy(hwnd: HWND, paths: &[PathBuf]) -> io::Result<()> {
    // CF_HDROP: 20-byte DROPFILES followed by a double-NUL Unicode path list.
    let mut data = vec![0u16; 10];
    data[0] = 20;
    data[8] = 1;
    for p in paths {
        data.extend(p.as_os_str().encode_wide());
        data.push(0);
    }
    data.push(0);
    unsafe {
        let h = GlobalAlloc(GMEM_MOVEABLE, data.len() * 2);
        if h.is_null() {
            return Err(io::Error::last_os_error());
        }
        let dst = GlobalLock(h);
        if dst.is_null() {
            GlobalFree(h);
            return Err(io::Error::last_os_error());
        }
        std::ptr::copy_nonoverlapping(data.as_ptr(), dst.cast(), data.len());
        GlobalUnlock(h);
        if OpenClipboard(hwnd) != 0 {
            let ok = EmptyClipboard() != 0 && !SetClipboardData(15, h).is_null();
            CloseClipboard();
            if ok {
                return Ok(());
            }
        }
        GlobalFree(h);
    }
    Err(io::Error::other("Clipboard busy. Try Copy again."))
}
pub fn save(src: &Path, to: &Path) -> io::Result<()> {
    if src.is_dir() {
        fs::create_dir(to)?;
        for child in entries(src)? {
            save(&child, &to.join(child.file_name().unwrap()))?;
        }
    } else {
        let mut input = fs::File::open(src)?;
        let mut out = fs::File::create_new(to)?;
        if let Err(e) = io::copy(&mut input, &mut out) {
            drop(out);
            let _ = fs::remove_file(to);
            return Err(e);
        }
    }
    Ok(())
}
