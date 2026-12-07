use std::io::{self, Read, Write};
use std::net::{Ipv4Addr, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use serde_json::{Value, json};

use crate::gamepad::Feedback;
use crate::protocol::{INPUT_PORT, rumble};
use crate::{Status, discovery};

const UI_PORT: u16 = 29_872;
const HTML: &str = include_str!("ui.html");
const JSON: &str = "application/json";
const HEADER_TIMEOUT: Duration = Duration::from_secs(1);
const TEST_DURATION: Duration = Duration::from_millis(220);

pub(super) fn start(
    name: String,
    mode: &'static str,
    socket: UdpSocket,
    status: Arc<Mutex<Status>>,
    feedback: Arc<Mutex<Feedback>>,
    running: Arc<AtomicBool>,
) -> io::Result<JoinHandle<()>> {
    let listener = match TcpListener::bind((Ipv4Addr::LOCALHOST, UI_PORT)) {
        Err(error) if error.kind() == io::ErrorKind::AddrInUse => {
            TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?
        }
        result => result?,
    };
    listener.set_nonblocking(true)?;
    let authority = listener.local_addr()?.to_string();
    let url = format!("http://{authority}");
    let dashboard = Dashboard {
        name,
        mode,
        authority,
        origin: url.clone(),
        socket,
        status,
        feedback,
    };
    let thread = thread::Builder::new()
        .name("local-dashboard".into())
        .spawn(move || {
            while running.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((mut stream, _)) => {
                        if let Err(error) = dashboard.serve(&mut stream)
                            && !crate::transient_udp_error(&error)
                            && error.kind() != io::ErrorKind::BrokenPipe
                        {
                            eprintln!("\nDashboard request failed: {error}");
                        }
                    }
                    Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(20));
                    }
                    Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
                    Err(error) => {
                        eprintln!("\nDashboard stopped: {error}");
                        break;
                    }
                }
            }
        })?;
    println!("Local dashboard: {url}");
    #[cfg(windows)]
    if let Err(error) = std::process::Command::new("cmd")
        .args(["/C", "start", "", &url])
        .spawn()
    {
        eprintln!("Could not open the dashboard in your browser: {error}");
    }
    Ok(thread)
}

struct Dashboard {
    name: String,
    mode: &'static str,
    authority: String,
    origin: String,
    socket: UdpSocket,
    status: Arc<Mutex<Status>>,
    feedback: Arc<Mutex<Feedback>>,
}

impl Dashboard {
    fn serve(&self, stream: &mut TcpStream) -> io::Result<()> {
        stream.set_write_timeout(Some(HEADER_TIMEOUT))?;
        let Some(headers) = read_headers(stream)? else {
            return respond(
                stream,
                "400 Bad Request",
                JSON,
                r#"{"error":"invalid request"}"#,
            );
        };
        let mut lines = headers.split("\r\n");
        let request = lines.next().unwrap_or_default();
        let mut host = None;
        let mut origin = None;
        for line in lines {
            let Some((key, value)) = line.split_once(':') else {
                return respond(
                    stream,
                    "400 Bad Request",
                    JSON,
                    r#"{"error":"invalid header"}"#,
                );
            };
            let value = value.trim();
            if key.eq_ignore_ascii_case("Host") {
                if host.replace(value).is_some() {
                    return respond(
                        stream,
                        "400 Bad Request",
                        JSON,
                        r#"{"error":"duplicate host"}"#,
                    );
                }
            } else if key.eq_ignore_ascii_case("Origin") && origin.replace(value).is_some() {
                return respond(
                    stream,
                    "400 Bad Request",
                    JSON,
                    r#"{"error":"duplicate origin"}"#,
                );
            }
        }

        // Host blocks DNS rebinding. Origin blocks cross-site browser POSTs.
        if host != Some(self.authority.as_str())
            || origin.is_some_and(|origin| origin != self.origin)
        {
            return respond(
                stream,
                "403 Forbidden",
                JSON,
                r#"{"error":"local dashboard only"}"#,
            );
        }

        let (status, kind, body) = match request
            .split_ascii_whitespace()
            .collect::<Vec<_>>()
            .as_slice()
        {
            ["GET", "/", "HTTP/1.1" | "HTTP/1.0"] => {
                return respond(stream, "200 OK", "text/html; charset=utf-8", HTML);
            }
            ["GET", "/api/status", "HTTP/1.1" | "HTTP/1.0"] => {
                ("200 OK", JSON, self.snapshot().to_string())
            }
            ["POST", "/api/rumble", "HTTP/1.1" | "HTTP/1.0"] => {
                let result = match self.test_rumble() {
                    Ok(true) => json!({"ok": true}),
                    Ok(false) => json!({"ok": false, "error": "no active phone"}),
                    Err(error) => {
                        eprintln!("\nCould not send test rumble: {error}");
                        return respond(
                            stream,
                            "500 Internal Server Error",
                            JSON,
                            r#"{"ok":false,"error":"rumble send failed"}"#,
                        );
                    }
                };
                ("200 OK", JSON, result.to_string())
            }
            [_, "/", "HTTP/1.1" | "HTTP/1.0"]
            | [_, "/api/status" | "/api/rumble", "HTTP/1.1" | "HTTP/1.0"] => (
                "405 Method Not Allowed",
                JSON,
                r#"{"error":"method not allowed"}"#.into(),
            ),
            _ => ("404 Not Found", JSON, r#"{"error":"not found"}"#.into()),
        };
        respond(stream, status, kind, &body)
    }

    fn snapshot(&self) -> Value {
        let ips: Vec<_> = discovery::lan_ips()
            .unwrap_or_default()
            .iter()
            .map(ToString::to_string)
            .collect();
        let status = *self.status.lock().expect("status lock poisoned");
        let hosts = ips.join(",");
        let name = encode_component(&self.name);
        let qr_url = format!("controller://connect?h={hosts}&p={INPUT_PORT}&n={name}");
        json!({
            "name": self.name,
            "port": INPUT_PORT,
            "ips": ips,
            "mode": self.mode,
            "connected": status.peer.is_some(),
            "client": status.peer.map(|peer| peer.to_string()).unwrap_or_default(),
            "hz": u32::try_from(status.hz).unwrap_or(u32::MAX),
            // The phone measures RTT from PG/PO; it does not send the measurement back.
            "rtt_ms": null,
            "qr_url": qr_url,
        })
    }

    fn test_rumble(&self) -> io::Result<bool> {
        let peer = {
            let mut feedback = self.feedback.lock().expect("feedback lock poisoned");
            let Some(peer) = feedback.peer else {
                return Ok(false);
            };
            self.socket.send_to(&rumble(180, 120), peer)?;
            feedback.test_peer = Some(peer);
            peer
        };
        thread::sleep(TEST_DURATION);

        let mut feedback = self.feedback.lock().expect("feedback lock poisoned");
        feedback.test_peer = None;
        self.socket.send_to(&rumble(0, 0), peer)?;
        let (large, small) = feedback.motors;
        if feedback.peer == Some(peer) && (large, small) != (0, 0) {
            self.socket.send_to(&rumble(large, small), peer)?;
        }
        Ok(true)
    }
}

fn read_headers(stream: &mut TcpStream) -> io::Result<Option<String>> {
    let deadline = Instant::now() + HEADER_TIMEOUT;
    let mut buffer = [0; 8192];
    let mut len = 0;
    while len < buffer.len() {
        let Some(remaining) = deadline.checked_duration_since(Instant::now()) else {
            break;
        };
        stream.set_read_timeout(Some(remaining.max(Duration::from_millis(1))))?;
        let read = stream.read(&mut buffer[len..])?;
        if read == 0 {
            break;
        }
        len += read;
        if let Some(end) = buffer[..len]
            .windows(4)
            .position(|bytes| bytes == b"\r\n\r\n")
        {
            return Ok(std::str::from_utf8(&buffer[..end]).ok().map(str::to_owned));
        }
    }
    Ok(None)
}

fn respond(stream: &mut TcpStream, status: &str, content_type: &str, body: &str) -> io::Result<()> {
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\n\
         Cache-Control: no-store\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n\
         Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'\r\n\r\n{body}",
        body.len()
    )
}

fn encode_component(value: &str) -> String {
    use std::fmt::Write as _;
    let mut encoded = String::new();
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || b"-._~".contains(&byte) {
            encoded.push(char::from(byte));
        } else {
            write!(encoded, "%{byte:02X}").expect("writing to a String cannot fail");
        }
    }
    encoded
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::SocketAddr;

    fn request(dashboard: &Dashboard, listener: &TcpListener, request: &str) -> String {
        thread::scope(|scope| {
            scope.spawn(|| {
                let (mut stream, _) = listener.accept().unwrap();
                dashboard.serve(&mut stream).unwrap();
            });
            let mut client = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
            client.set_read_timeout(Some(HEADER_TIMEOUT)).unwrap();
            client.write_all(request.as_bytes()).unwrap();
            let mut response = String::new();
            client.read_to_string(&mut response).unwrap();
            response
        })
    }

    #[test]
    fn local_dashboard_serves_status_and_pulses_active_phone() {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let authority = listener.local_addr().unwrap().to_string();
        let phone = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        phone.set_read_timeout(Some(HEADER_TIMEOUT)).unwrap();
        let peer: SocketAddr = phone.local_addr().unwrap();
        let dashboard = Dashboard {
            name: "Mani PC & café".into(),
            mode: "Dry run",
            authority: authority.clone(),
            origin: format!("http://{authority}"),
            socket: UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap(),
            status: Arc::new(Mutex::new(Status::default())),
            feedback: Arc::new(Mutex::new(Feedback::default())),
        };
        let get = |path| {
            request(
                &dashboard,
                &listener,
                &format!("GET {path} HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
            )
        };
        let post = |origin: &str| {
            request(
                &dashboard,
                &listener,
                &format!(
                    "POST /api/rumble HTTP/1.1\r\nHost: {authority}\r\nOrigin: {origin}\r\nContent-Length: 0\r\n\r\n"
                ),
            )
        };
        assert!(get("/").ends_with(HTML));
        assert!(post(&dashboard.origin).contains("no active phone"));
        assert!(post("https://example.com").starts_with("HTTP/1.1 403"));
        assert!(
            request(
                &dashboard,
                &listener,
                "GET / HTTP/1.1\r\nHost: example.com\r\n\r\n"
            )
            .starts_with("HTTP/1.1 403")
        );

        *dashboard.status.lock().unwrap() = Status {
            peer: Some(peer),
            hz: 120,
            ..Status::default()
        };
        dashboard.feedback.lock().unwrap().set_peer(Some(peer));
        let response = get("/api/status");
        let status: Value =
            serde_json::from_str(response.split_once("\r\n\r\n").unwrap().1).unwrap();
        assert_eq!(status["connected"], true);
        assert_eq!(status["client"], peer.to_string());
        assert_eq!(status["hz"], 120);
        assert_eq!(status["rtt_ms"], Value::Null);
        assert_eq!(status["port"], INPUT_PORT);
        assert!(
            status["qr_url"]
                .as_str()
                .unwrap()
                .ends_with("&p=29870&n=Mani%20PC%20%26%20caf%C3%A9")
        );

        let started = Instant::now();
        assert!(post(&dashboard.origin).ends_with(r#"{"ok":true}"#));
        assert!(started.elapsed() >= TEST_DURATION);
        let mut packet = [0; 8];
        for expected in [*b"RB\xb4\x78", *b"RB\0\0"] {
            let (len, from) = phone.recv_from(&mut packet).unwrap();
            assert_eq!(from, dashboard.socket.local_addr().unwrap());
            assert_eq!(packet[..len], expected);
        }
    }

    #[test]
    fn embedded_qr_round_trips_all_six_versions_with_node_if_available() {
        let result = std::process::Command::new("node")
            .arg(concat!(env!("CARGO_MANIFEST_DIR"), "/src/ui_qr_test.cjs"))
            .output();
        match result {
            Ok(output) => assert!(
                output.status.success(),
                "{}",
                String::from_utf8_lossy(&output.stderr)
            ),
            Err(error) if error.kind() == io::ErrorKind::NotFound => {
                eprintln!("Skipping browser JavaScript verification because Node is unavailable");
            }
            Err(error) => panic!("Could not run JavaScript verification: {error}"),
        }
    }
}
