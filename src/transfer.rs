use std::{
    io::{self, Read, Write},
    sync::atomic::{AtomicUsize, Ordering},
};
use windows_sys::Win32::System::Power::{
    ES_CONTINUOUS, ES_SYSTEM_REQUIRED, SetThreadExecutionState,
};

static IN_FLIGHT: AtomicUsize = AtomicUsize::new(0);

// Each HTTP worker handles just one transfer at a time. Restore that thread's
// previous power state even on a network error. Never request display power.
pub struct Active(u32);
impl Active {
    pub fn new() -> Self {
        IN_FLIGHT.fetch_add(1, Ordering::Relaxed);
        Self(unsafe { SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED) })
    }
}
impl Drop for Active {
    fn drop(&mut self) {
        IN_FLIGHT.fetch_sub(1, Ordering::Relaxed);
        if self.0 != 0 {
            unsafe {
                SetThreadExecutionState(self.0 | ES_CONTINUOUS);
            }
        }
    }
}

pub fn busy() -> bool {
    IN_FLIGHT.load(Ordering::Relaxed) != 0
}

// Batch the short reads produced by TCP into large storage writes, and vice versa.
// Read exactly the advertised length so the next file in a stream stays intact.
pub fn copy(
    input: &mut impl Read,
    output: &mut (impl Write + ?Sized),
    mut remaining: u64,
) -> io::Result<()> {
    let mut buf = vec![0; remaining.min(256 * 1024) as usize];
    while remaining > 0 {
        let n = remaining.min(buf.len() as u64) as usize;
        input.read_exact(&mut buf[..n])?;
        output.write_all(&buf[..n])?;
        remaining -= n as u64;
    }
    Ok(())
}
#[test]
fn exact_framing() {
    let bytes = vec![42; 300001];
    let mut src = &bytes[..];
    let mut dst = vec![];
    copy(&mut src, &mut dst, 300000).unwrap();
    assert_eq!(dst, bytes[..300000]);
    assert_eq!(src, &[42]);
    assert!(copy(&mut src, &mut dst, 2).is_err());
}
