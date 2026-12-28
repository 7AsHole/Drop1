use crate::{Ipv4Addr, UdpSocket, hub};
use mdns_sd::{ServiceDaemon, ServiceInfo};
use std::{thread, time::Duration};

pub fn current() -> Option<Ipv4Addr> {
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("192.0.2.1:80").ok()?;
    match socket.local_addr().ok()?.ip() {
        std::net::IpAddr::V4(ip) if ip.is_private() => Some(ip),
        _ => None,
    }
}

struct Advertisement(ServiceDaemon, String);
impl Drop for Advertisement {
    fn drop(&mut self) {
        if let Ok(rx) = self.0.unregister(&self.1) {
            let _ = rx.recv_timeout(Duration::from_millis(500));
        }
        let _ = self.0.shutdown();
    }
}
fn publish(ip: Ipv4Addr, tag: &str) -> Result<Advertisement, mdns_sd::Error> {
    let name = format!("Drop1-W-{tag}");
    let info = ServiceInfo::new(
        "_drop1._tcp.local.",
        &name,
        &format!("d1-{tag}.local."),
        ip.to_string().as_str(),
        8787,
        None,
    )?;
    let fullname = info.get_fullname().to_string();
    let daemon = ServiceDaemon::new()?;
    // mdns-sd 0.17 can immediately reschedule an already armed timer at zero.
    // Our six-second route check handles primary address changes separately.
    daemon.set_ip_check_interval(60)?;
    daemon.register(info)?;
    Ok(Advertisement(daemon, fullname))
}

pub fn start(fixed: Option<Ipv4Addr>) {
    thread::spawn(move || {
        let mut active = None;
        let mut last = None;
        // Stable browser hostname, independent of any secret or device name.
        let tag = hub::lan_id();
        loop {
            let next = fixed.or_else(current);
            if next != last {
                drop(active.take());
                hub::network(next);
                last = next;
            }
            if active.is_none()
                && let Some(ip) = next
            {
                active = publish(ip, &tag).ok();
            }
            thread::sleep(Duration::from_secs(6));
        }
    });
}

#[test]
#[ignore = "requires a live multicast-capable private LAN"]
fn live_advertisement() {
    use mdns_sd::ServiceEvent;
    let ip = current().expect("private IPv4");
    let tag = format!("{:016x}", getrandom::u64().unwrap());
    let client = ServiceDaemon::new().unwrap();
    let events = client.browse("_drop1._tcp.local.").unwrap();
    let ad = publish(ip, &tag).unwrap();
    let start = std::time::Instant::now();
    let mut found = false;
    while start.elapsed() < Duration::from_secs(12) {
        if let Ok(ServiceEvent::ServiceResolved(info)) =
            events.recv_timeout(Duration::from_millis(500))
            && info.get_fullname().eq_ignore_ascii_case(&ad.1)
            && info.get_port() == 8787
            && info.get_addresses_v4().contains(&ip)
        {
            found = true;
            break;
        }
    }
    drop(ad);
    let _ = client.shutdown();
    assert!(found, "mDNS advertisement not resolved");
}
