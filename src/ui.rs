use crate::{clipboard, hub};
static STAGE: OnceLock<std::path::PathBuf> = OnceLock::new();
static SAVE_AS: OnceLock<std::path::PathBuf> = OnceLock::new();
fn staged_command(hwnd: HWND, cmd: usize) -> io::Result<()> {
    let Some(stage) = STAGE.get() else {
        return Ok(());
    };
    let dir = stage.join("files");
    let single = std::env::args().nth(6).as_deref() == Some("file");
    let status = |msg: &str| unsafe {
        SetDlgItemTextW(hwnd, 11, wide(msg).as_ptr());
    };
    if stage.join("failed").exists() {
        status("Transfer failed. Cancel and try again.");
        return Ok(());
    }
    if !stage.join("ready").exists() {
        if dir.exists() {
            return Ok(());
        }
        if cmd == 3 && single {
            let Some(p) = rfd::FileDialog::new()
                .set_directory(DIR.get().unwrap())
                .save_file()
            else {
                return Ok(());
            };
            if p.exists() {
                return Err(io::Error::other("Choose a new file name."));
            }
            let _ = SAVE_AS.set(p);
        }
        clipboard::cleanup();
        std::fs::create_dir_all(&dir)?;
        status("Receiving files…");
        unsafe {
            SetTimer(hwnd, 10, 200, None);
        }
        return Ok(());
    }
    let paths = clipboard::entries(&dir)?;
    if cmd == 4 && SAVE_AS.get().is_none() {
        clipboard::copy(hwnd, &paths)?;
        status("Copied. Paste now, or choose Save or Cancel.");
        return Ok(());
    }
    let base = DIR.get().unwrap();
    let dest = if cmd == 3 && single {
        let Some(p) = rfd::FileDialog::new()
            .set_directory(base)
            .set_file_name(paths[0].file_name().unwrap().to_string_lossy())
            .save_file()
        else {
            return Ok(());
        };
        Some(p)
    } else if cmd == 4 {
        SAVE_AS.get().cloned()
    } else {
        None
    };
    let folder = if cmd == 3 && !single {
        let Some(p) = rfd::FileDialog::new().set_directory(base).pick_folder() else {
            return Ok(());
        };
        p
    } else {
        std::path::PathBuf::from(base)
    };
    let targets: Vec<_> = paths
        .iter()
        .map(|p| {
            dest.clone()
                .unwrap_or_else(|| folder.join(p.file_name().unwrap()))
        })
        .collect();
    if targets.iter().any(|t| t.exists() || t.starts_with(stage)) {
        return Err(io::Error::other(
            "Choose a new name or an empty destination.",
        ));
    }
    status("Saving…");
    for (src, to) in paths.iter().zip(targets) {
        clipboard::save(src, &to)?;
    }
    std::process::exit(0)
}
use std::{
    io,
    ptr::{null, null_mut},
    sync::{
        OnceLock,
        atomic::{AtomicIsize, Ordering},
    },
};
use windows_sys::{
    Win32::{
        Foundation::*,
        Graphics::{Dwm::*, Gdi::*},
        System::LibraryLoader::GetModuleHandleW,
        UI::{Shell::*, WindowsAndMessaging::*},
    },
    core::w,
};
static TRAY: AtomicIsize = AtomicIsize::new(0);
static DIR: OnceLock<String> = OnceLock::new();
fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain([0]).collect()
}
pub fn error(s: &str) {
    unsafe {
        MessageBoxW(null_mut(), wide(s).as_ptr(), w!("Drop1"), MB_ICONERROR);
    }
}
fn show() {
    // Keep browser shell extensions out of the long-lived tray process.
    if let Ok(exe) = std::env::current_exe() {
        let _ = std::process::Command::new(exe)
            .arg("--dashboard")
            .env("DROP_DASHBOARD", hub::dashboard())
            .spawn();
    }
}
pub fn launch() {
    let Ok(url) = std::env::var("DROP_DASHBOARD") else {
        return;
    };
    if !url.starts_with("http://") {
        return;
    }
    unsafe {
        ShellExecuteW(
            null_mut(),
            w!("open"),
            wide(&url).as_ptr(),
            null(),
            null(),
            SW_NORMAL,
        );
    }
}
pub fn reopen(selection: usize) -> io::Result<()> {
    unsafe {
        let hwnd = FindWindowW(w!("Drop1Tray"), null());
        if hwnd.is_null() {
            return Err(io::Error::new(
                io::ErrorKind::AddrInUse,
                "Port 8787 is busy. Close the old receiver.",
            ));
        }
        PostMessageW(hwnd, WM_APP + 2, selection, 0);
    }
    Ok(())
}
fn icon() -> NOTIFYICONDATAW {
    let mut d = NOTIFYICONDATAW::default();
    d.cbSize = std::mem::size_of_val(&d) as u32;
    d.hWnd = TRAY.load(Ordering::Relaxed) as HWND;
    d.uID = 1;
    d
}
pub fn quit() -> ! {
    unsafe {
        Shell_NotifyIconW(NIM_DELETE, &icon());
    }
    std::process::exit(0)
}
pub fn notify(title: &str, text: &str) {
    let mut d = icon();
    if d.hWnd.is_null() {
        return;
    }
    d.uFlags = NIF_INFO;
    for (a, b) in d.szInfoTitle.iter_mut().take(63).zip(title.encode_utf16()) {
        *a = b
    }
    for (a, b) in d.szInfo.iter_mut().take(255).zip(text.encode_utf16()) {
        *a = b
    }
    unsafe {
        Shell_NotifyIconW(NIM_MODIFY, &d);
    }
}
fn register_icon() {
    let mut d = icon();
    d.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
    d.uCallbackMessage = WM_APP + 1;
    d.szTip[..5].copy_from_slice(&wide("Drop1")[..5]);
    unsafe {
        d.hIcon = LoadIconW(GetModuleHandleW(null()), 1usize as _);
        Shell_NotifyIconW(NIM_ADD, &d);
    }
}
static RESTART: OnceLock<u32> = OnceLock::new();
// Both windows and their controls are created and dispatched on their owning thread.
unsafe extern "system" fn dispatch(hwnd: HWND, msg: u32, wp: usize, lp: isize) -> isize {
    unsafe {
        if RESTART.get() == Some(&msg) {
            register_icon();
            return 0;
        }
        if msg == WM_APP + 2 || (msg == WM_APP + 1 && lp as u32 == WM_LBUTTONUP) {
            if msg == WM_APP + 2 && wp != 0 {
                dispatch_selection(wp)
            } else {
                show()
            }
            return 0;
        }
        if msg == WM_APP + 1 && lp as u32 == WM_RBUTTONUP {
            let menu = CreatePopupMenu();
            AppendMenuW(menu, MF_STRING, 1, w!("Open Drop1"));
            AppendMenuW(menu, MF_STRING, 2, w!("Received files"));
            let update_label = match crate::update::has_update() {
                Some(tag) => format!("Update to {tag}…"),
                None => "Check for updates".to_owned(),
            };
            AppendMenuW(menu, MF_STRING, 4, wide(&update_label).as_ptr());
            AppendMenuW(menu, MF_STRING, 3, w!("Quit"));
            let mut pt = POINT::default();
            GetCursorPos(&mut pt);
            SetForegroundWindow(hwnd);
            let choice = TrackPopupMenu(
                menu,
                TPM_RETURNCMD | TPM_RIGHTBUTTON,
                pt.x,
                pt.y,
                0,
                hwnd,
                null(),
            );
            DestroyMenu(menu);
            match choice {
                1 => show(),
                2 => {
                    let _ = std::process::Command::new("explorer.exe")
                        .arg(hub::folder())
                        .spawn();
                }
                3 => quit(),
                4 => {
                    if let Some(tag) = crate::update::has_update() {
                        notify("Downloading update", &format!("Downloading Drop1 {tag}…"));
                        crate::update::install_async();
                    } else {
                        std::thread::spawn(|| {
                            let _ = crate::update::check(true);
                        });
                    }
                }
                _ => {}
            }
            return 0;
        }
        match msg {
            WM_DRAWITEM if DIR.get().is_some() && lp != 0 => {
                use windows_sys::Win32::UI::Controls::{DRAWITEMSTRUCT, ODS_FOCUS, ODS_SELECTED};
                let item = &*(lp as *const DRAWITEMSTRUCT);
                let dc = item.hDC;
                let saved = SaveDC(dc);
                let mut r = item.rcItem;
                let pressed = item.itemState & ODS_SELECTED != 0;
                let bg = if pressed {
                    0x494949
                } else if item.CtlID == 1 {
                    0x363636
                } else {
                    0x1b1b1b
                };
                let border = if item.itemState & ODS_FOCUS != 0 {
                    0x999999
                } else {
                    0x454545
                };
                FillRect(dc, &r, GetStockObject(BLACK_BRUSH) as _);
                SelectObject(dc, GetStockObject(DC_BRUSH));
                SetDCBrushColor(dc, bg);
                SelectObject(dc, GetStockObject(DC_PEN));
                SetDCPenColor(dc, border);
                RoundRect(dc, r.left, r.top, r.right, r.bottom, 15, 15);
                SelectObject(dc, SendMessageW(item.hwndItem, WM_GETFONT, 0, 0) as _);
                SetTextColor(dc, 0xeeeeee);
                SetBkMode(dc, TRANSPARENT as i32);
                let mut text = [0u16; 32];
                let n = GetWindowTextW(item.hwndItem, text.as_mut_ptr(), 32);
                DrawTextW(
                    dc,
                    text.as_ptr(),
                    n,
                    &mut r,
                    DT_CENTER | DT_VCENTER | DT_SINGLELINE,
                );
                RestoreDC(dc, saved);
                return 1;
            }
            WM_CTLCOLORSTATIC | WM_CTLCOLOREDIT => {
                SetTextColor(wp as _, 0xffffff);
                SetBkColor(wp as _, 0);
                return GetStockObject(BLACK_BRUSH) as isize;
            }
            WM_TIMER if wp == 10 && DIR.get().is_some() => {
                if let Some(p) = STAGE.get()
                    && (p.join("ready").exists() || p.join("failed").exists())
                {
                    KillTimer(hwnd, 10);
                    if let Err(e) = staged_command(hwnd, 4) {
                        error(&e.to_string())
                    }
                }
                return 0;
            }
            WM_COMMAND if DIR.get().is_some() => {
                let cmd = wp & 65535;
                if matches!(cmd, 1 | 3 | 4)
                    && STAGE.get().is_some_and(|p| {
                        cmd == 4
                            || p.join("files").exists()
                            || (cmd == 3 && std::env::args().nth(6).as_deref() == Some("file"))
                    })
                {
                    if let Err(e) = staged_command(hwnd, cmd) {
                        error(&e.to_string())
                    }
                    return 0;
                }
                let dest = match wp & 65535 {
                    1 => DIR.get().cloned(),
                    3 => rfd::FileDialog::new()
                        .set_directory(DIR.get().unwrap())
                        .pick_folder()
                        .map(|p| p.display().to_string()),
                    2 => std::process::exit(1),
                    _ => None,
                };
                if let Some(p) = dest {
                    println!("{p}");
                    std::process::exit(0)
                }
                return 0;
            }
            WM_CLOSE if DIR.get().is_some() => std::process::exit(1),
            _ => {}
        }
        DefWindowProcW(hwnd, msg, wp, lp)
    }
}
unsafe fn window(class: *const u16, title: *const u16, visible: bool) -> HWND {
    unsafe {
        let instance = GetModuleHandleW(null());
        let wc = WNDCLASSW {
            lpfnWndProc: Some(dispatch),
            hInstance: instance,
            lpszClassName: class,
            hbrBackground: GetStockObject(BLACK_BRUSH) as _,
            hCursor: LoadCursorW(null_mut(), IDC_ARROW),
            hIcon: LoadIconW(instance, 1usize as _),
            ..Default::default()
        };
        RegisterClassW(&wc);
        CreateWindowExW(
            if visible { WS_EX_TOPMOST } else { 0 },
            class,
            title,
            WS_CAPTION | WS_SYSMENU,
            (GetSystemMetrics(SM_CXSCREEN) - 490) / 2,
            (GetSystemMetrics(SM_CYSCREEN) - 336) / 2,
            490,
            336,
            null_mut(),
            null_mut(),
            instance,
            null(),
        )
    }
}
fn pump() {
    unsafe {
        let mut msg = MSG::default();
        while GetMessageW(&mut msg, null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
}
fn dispatch_selection(id: usize) {
    match hub::explorer(id) {
        Ok(true) => {}
        Ok(false) => show(),
        Err(e) => error(&e.to_string()),
    }
}
pub fn tray(open: bool, selection: usize) {
    unsafe {
        let hwnd = window(w!("Drop1Tray"), w!("Drop1"), false);
        TRAY.store(hwnd as isize, Ordering::Relaxed);
        let _ = RESTART.set(RegisterWindowMessageW(w!("TaskbarCreated")));
        register_icon();
    }
    if selection != 0 {
        dispatch_selection(selection)
    } else if open {
        show()
    }
    pump()
}
pub fn prompt(files: &str, dir: &str, peer: &str) {
    DIR.set(dir.into()).unwrap();
    if let Some(id) = std::env::args()
        .nth(5)
        .filter(|s| s.len() == 32 && s.bytes().all(|c| c.is_ascii_hexdigit()))
    {
        let _ = STAGE.set(clipboard::root(&id));
    }
    unsafe {
        let hwnd = window(w!("Drop1Request"), w!("Drop - Incoming file"), true);
        if hwnd.is_null() {
            std::process::exit(1)
        }
        DwmSetWindowAttribute(
            hwnd,
            DWMWA_USE_IMMERSIVE_DARK_MODE as _,
            &1i32 as *const _ as _,
            4,
        );
        let control =
            |class: *const u16, label: &str, id: i32, x, y, width, height, style, font| {
                let child = CreateWindowExW(
                    0,
                    class,
                    wide(label).as_ptr(),
                    WS_VISIBLE | WS_CHILD | style,
                    x,
                    y,
                    width,
                    height,
                    hwnd,
                    id as _,
                    null_mut(),
                    null(),
                );
                let face = CreateFontW(font, 0, 0, 0, 400, 0, 0, 0, 1, 0, 0, 5, 0, w!("Segoe UI"));
                SendMessageW(child, WM_SETFONT, face as usize, 1);
                child
            };
        control(
            w!("STATIC"),
            &format!("Incoming from {peer}"),
            10,
            22,
            19,
            430,
            34,
            0,
            25,
        );
        control(
            w!("EDIT"),
            files,
            65535,
            22,
            68,
            430,
            96,
            ES_MULTILINE as u32
                | ES_READONLY as u32
                | (if files.lines().count() > 4 {
                    WS_VSCROLL
                } else {
                    0
                })
                | ES_AUTOVSCROLL as u32,
            18,
        );
        control(w!("STATIC"), dir, 11, 22, 178, 430, 42, 0x80 | 0x8000, 16);
        for (index, (i, label)) in [(1, "Save"), (3, "Save as…"), (4, "Copy"), (2, "Cancel")]
            .into_iter()
            .enumerate()
        {
            let x = 22 + index as i32 * 110;
            control(
                w!("BUTTON"),
                label,
                i,
                x,
                232,
                100,
                40,
                WS_TABSTOP | BS_OWNERDRAW as u32,
                17,
            );
        }
        ShowWindow(hwnd, SW_SHOW);
        SetForegroundWindow(hwnd);
        pump()
    }
}
