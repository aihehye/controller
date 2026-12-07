use std::io;
use std::net::{Ipv4Addr, UdpSocket};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use crate::protocol::{DISCOVERY_PORT, DISCOVERY_PROBE, INPUT_PORT};

const INTERVAL: Duration = Duration::from_millis(500);

pub fn host_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "Controller Host".into())
}

pub fn start(name: &str) -> io::Result<JoinHandle<()>> {
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, DISCOVERY_PORT))?;
    socket.set_broadcast(true)?;

    let name = serde_json::json!(name);
    let beacon = format!(r#"{{"magic":"PAD0","name":{name},"port":{INPUT_PORT},"v":1}}"#);

    thread::Builder::new()
        .name("lan-discovery".into())
        .spawn(move || serve(&socket, beacon.as_bytes()))
}

fn serve(socket: &UdpSocket, beacon: &[u8]) {
    let mut next_beacon = Instant::now();
    let mut buffer = [0; 65_536];
    let mut broadcast_failed = false;

    loop {
        let now = Instant::now();
        if now >= next_beacon {
            let result = socket.send_to(beacon, (Ipv4Addr::BROADCAST, DISCOVERY_PORT));
            if let Err(error) = &result
                && !broadcast_failed
            {
                eprintln!("\nDiscovery broadcast failed: {error}");
            }
            broadcast_failed = result.is_err();
            next_beacon = now + INTERVAL;
        }

        if let Err(error) =
            socket.set_read_timeout(Some(next_beacon.saturating_duration_since(now)))
        {
            eprintln!("\nDiscovery stopped: {error}");
            return;
        }
        match socket.recv_from(&mut buffer) {
            Ok((len, from)) if &buffer[..len] == DISCOVERY_PROBE => {
                let _ = socket.send_to(beacon, from);
            }
            Ok(_) => {}
            Err(error) if crate::transient_udp_error(&error) => {}
            Err(error) => {
                eprintln!("\nDiscovery stopped: {error}");
                return;
            }
        }
    }
}

pub fn lan_ips() -> io::Result<Vec<Ipv4Addr>> {
    let mut addresses: Vec<_> = if_addrs::get_if_addrs()?
        .into_iter()
        .filter_map(|interface| match interface.ip() {
            std::net::IpAddr::V4(ip) if !ip.is_loopback() && !ip.is_unspecified() => Some(ip),
            _ => None,
        })
        .collect();
    addresses.sort_unstable();
    addresses.dedup();
    Ok(addresses)
}
