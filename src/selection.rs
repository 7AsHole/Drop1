// Explorer hands this short-lived local COM server one IDataObject per invocation.
use std::{ffi::c_void, path::PathBuf, sync::mpsc, time::Duration};
use windows::{
    Win32::{
        Foundation::{CLASS_E_NOAGGREGATION, E_FAIL, E_INVALIDARG, E_POINTER, POINTL},
        System::{Com::*, Ole::*, SystemServices::MODIFIERKEYS_FLAGS},
        UI::Shell::{IShellItemArray, SHCreateShellItemArrayFromDataObject, SIGDN_FILESYSPATH},
    },
    core::{BOOL, GUID, IUnknown, Interface, Ref, Result, implement},
};

pub fn class(route: &str) -> GUID {
    use sha2::{Digest, Sha256};
    let hash = Sha256::digest(format!("Drop1.Selection.v1/{route}").as_bytes());
    let mut bytes: [u8; 16] = hash[..16].try_into().unwrap();
    bytes[6] = (bytes[6] & 15) | 0x80;
    bytes[8] = (bytes[8] & 63) | 0x80;
    GUID::from_u128(u128::from_be_bytes(bytes))
}

#[implement(IClassFactory)]
struct Factory(mpsc::Sender<()>, String);
impl IClassFactory_Impl for Factory_Impl {
    fn CreateInstance(
        &self,
        outer: Ref<IUnknown>,
        iid: *const GUID,
        out: *mut *mut c_void,
    ) -> Result<()> {
        if iid.is_null() || out.is_null() {
            return Err(E_POINTER.into());
        }
        if !outer.is_null() {
            return Err(CLASS_E_NOAGGREGATION.into());
        }
        let target: IDropTarget = Selection(self.0.clone(), self.1.clone()).into();
        // COM passes a valid requested IID and an output slot for the new interface.
        unsafe { target.query(iid, out).ok() }
    }
    fn LockServer(&self, _: BOOL) -> Result<()> {
        Ok(())
    }
}

fn paths(data: &IDataObject) -> Result<Vec<PathBuf>> {
    // The shell owns the selection. Each SIGDN_FILESYSPATH is allocated with CoTaskMemAlloc.
    unsafe {
        let array: IShellItemArray = SHCreateShellItemArrayFromDataObject(data)?;
        let count = array.GetCount()?;
        if !(1..=256).contains(&count) {
            return Err(E_INVALIDARG.into());
        }
        let mut paths = Vec::with_capacity(count as usize);
        for i in 0..count {
            let text = array.GetItemAt(i)?.GetDisplayName(SIGDN_FILESYSPATH)?;
            let path = text.to_string();
            CoTaskMemFree(Some(text.0.cast()));
            paths.push(PathBuf::from(path.map_err(|_| E_INVALIDARG)?));
        }
        Ok(paths)
    }
}
#[implement(IDropTarget)]
struct Selection(mpsc::Sender<()>, String);
impl IDropTarget_Impl for Selection_Impl {
    fn DragEnter(
        &self,
        _: Ref<IDataObject>,
        _: MODIFIERKEYS_FLAGS,
        _: &POINTL,
        e: *mut DROPEFFECT,
    ) -> Result<()> {
        unsafe {
            if let Some(e) = e.as_mut() {
                *e = DROPEFFECT_COPY;
            }
        }
        Ok(())
    }
    fn DragOver(&self, _: MODIFIERKEYS_FLAGS, _: &POINTL, e: *mut DROPEFFECT) -> Result<()> {
        unsafe {
            if let Some(e) = e.as_mut() {
                *e = DROPEFFECT_COPY;
            }
        }
        Ok(())
    }
    fn DragLeave(&self) -> Result<()> {
        Ok(())
    }
    fn Drop(
        &self,
        data: Ref<IDataObject>,
        _: MODIFIERKEYS_FLAGS,
        _: &POINTL,
        e: *mut DROPEFFECT,
    ) -> Result<()> {
        let result = (|| -> Result<()> {
            let selection = paths(data.ok()?)?;
            let route = if self.1 == "default" {
                None
            } else {
                Some(self.1.clone())
            };
            let id = crate::hub::stage(selection, route).map_err(|_| E_FAIL)?;
            let exe = std::env::current_exe().map_err(|_| E_FAIL)?;
            std::process::Command::new(exe)
                .arg("--staged")
                .arg(id.to_string())
                .spawn()
                .map_err(|_| E_FAIL)?;
            Ok(())
        })();
        unsafe {
            if let Some(e) = e.as_mut() {
                *e = if result.is_ok() {
                    DROPEFFECT_COPY
                } else {
                    DROPEFFECT_NONE
                };
            }
        }
        let _ = self.0.send(());
        result
    }
}
pub fn run(route: String) -> Result<()> {
    if route != "default" && !(route.len() == 32 && route.bytes().all(|c| c.is_ascii_hexdigit())) {
        return Err(E_INVALIDARG.into());
    }
    let (tx, rx) = mpsc::channel();
    let clsid = class(&route);
    let factory: IClassFactory = Factory(tx, route).into();
    // MTA calls are dispatched by COM. Keep the server alive until all shell callbacks return.
    unsafe {
        CoInitializeEx(None, COINIT_MULTITHREADED).ok()?;
        let registration =
            CoRegisterClassObject(&clsid, &factory, CLSCTX_LOCAL_SERVER, REGCLS_MULTIPLEUSE)?;
        if rx.recv_timeout(Duration::from_secs(30)).is_ok() {
            while rx.recv_timeout(Duration::from_secs(2)).is_ok() {}
        }
        CoRevokeClassObject(registration)?;
        drop(factory);
        CoUninitialize();
    }
    Ok(())
}

#[test]
fn reads_shell_selection() -> Result<()> {
    use windows::{
        Win32::UI::Shell::{BHID_DataObject, ILCreateFromPathW, SHCreateShellItemArrayFromIDLists},
        core::HSTRING,
    };
    let root = std::env::current_dir().unwrap();
    let files = [
        root.join("README.md"),
        root.join("src"),
        root.join("tests"),
        root.join("Cargo.toml"),
        root.join("Cargo.lock"),
    ];
    unsafe {
        CoInitializeEx(None, COINIT_APARTMENTTHREADED).ok()?;
        let pidls = files
            .each_ref()
            .map(|p| ILCreateFromPathW(&HSTRING::from(p.as_os_str())).cast_const());
        assert!(pidls.iter().all(|p| !p.is_null()));
        let array = SHCreateShellItemArrayFromIDLists(&pidls)?;
        for p in pidls {
            CoTaskMemFree(Some(p.cast()));
        }
        let data: IDataObject = array.BindToHandler(None, &BHID_DataObject)?;
        assert_eq!(paths(&data)?, files);
        drop(data);
        drop(array);
        CoUninitialize();
    }
    Ok(())
}
