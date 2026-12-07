mod discovery;
mod gamepad;
mod protocol;
mod ui;

use std::collections::VecDeque;
use std::error::Error;
use std::io::{self, IsTerminal, Write};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::process::ExitCode;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use gamepad::{Feedback, Gamepad};
use protocol::{DISCOVERY_PORT, INPUT_PORT, Packet, Session, State};

const INPUT_READ_TIMEOUT: Duration = Duration::from_millis(2);
const STATUS_INTERVAL: Duration = Duration::from_millis(500);
const STATUS_WINDOW: Duration = Duration::from_secs(1);

fn main() -> ExitCode {
    let usage = "Usage: controller-host [--dry-run] [--no-ui]";
    let args: Vec<_> = std::env::args_os().skip(1).collect();
    match args.as_slice() {
        [arg] if arg == "--help" || arg == "-h" => {
            println!("{usage}");
            return ExitCode::SUCCESS;
        }
        _ if args
            .iter()
            .any(|arg| arg != "--dry-run" && arg != "--no-ui") =>
        {
            eprintln!("{usage}");
            return ExitCode::FAILURE;
        }
        _ => {}
    }

    let dry_run = args.iter().any(|arg| arg == "--dry-run");
    let no_ui = args.iter().any(|arg| arg == "--no-ui");
    match run(dry_run, no_ui) {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("Controller host: {error}");
            ExitCode::FAILURE
        }
    }
}

fn run(dry_run: bool, no_ui: bool) -> Result<(), Box<dyn Error>> {
    #[cfg(windows)]
    let _timer_guard = TimerResolutionGuard::new(1);
    #[cfg(windows)]
    raise_process_priority();

    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, INPUT_PORT))
        .map_err(|error| format!("Cannot bind input UDP port {INPUT_PORT}: {error}"))?;
    socket.set_read_timeout(Some(INPUT_READ_TIMEOUT))?;

    let feedback = Arc::new(Mutex::new(Feedback::default()));
    let mut pad = Gamepad::open(dry_run, &socket, Arc::clone(&feedback))?;
    let name = discovery::host_name();
    let _discovery = discovery::start(&name)
        .map_err(|error| format!("Cannot start discovery on UDP port {DISCOVERY_PORT}: {error}"))?;

    let running = Arc::new(AtomicBool::new(true));
    let stop = Arc::clone(&running);
    ctrlc::set_handler(move || stop.store(false, Ordering::Relaxed))?;

    let ips = match discovery::lan_ips() {
        Ok(ips) if ips.is_empty() => "no LAN IPv4 address".to_owned(),
        Ok(ips) => ips
            .iter()
            .map(ToString::to_string)
            .collect::<Vec<_>>()
            .join(", "),
        Err(error) => format!("LAN addresses unavailable ({error})"),
    };
    let mode = if dry_run { "Dry run" } else { "Xbox 360" };
    println!("{mode} | UDP input {INPUT_PORT}, discovery {DISCOVERY_PORT} | LAN {ips}");

    let status = Arc::new(Mutex::new(Status::default()));
    let ui_thread = if no_ui {
        None
    } else {
        match socket.try_clone().and_then(|socket| {
            ui::start(
                name,
                mode,
                socket,
                Arc::clone(&status),
                Arc::clone(&feedback),
                Arc::clone(&running),
            )
        }) {
            Ok(thread) => Some(thread),
            Err(error) => {
                eprintln!("Could not start local dashboard: {error}");
                None
            }
        }
    };
    let status_running = Arc::clone(&running);
    let status_feedback = Arc::clone(&feedback);
    let terminal_status = Arc::clone(&status);
    let status_thread = thread::Builder::new()
        .name("terminal-status".into())
        .spawn(move || show_status(&status_running, &status_feedback, &terminal_status))?;

    let monitor = Monitor::new(&status, status_thread.thread());
    let result = receive(&socket, &mut pad, &feedback, &running, monitor);
    feedback
        .lock()
        .expect("feedback lock poisoned")
        .set_peer(None);
    let neutral = pad.update(State::default());
    running.store(false, Ordering::Relaxed);
    status_thread.thread().unpark();
    let _ = status_thread.join();
    if let Some(ui_thread) = ui_thread {
        let _ = ui_thread.join();
    }
    result.and(neutral)
}

#[cfg(windows)]
struct TimerResolutionGuard(Option<u32>);

#[cfg(windows)]
impl TimerResolutionGuard {
    fn new(period_ms: u32) -> Self {
        const TIMERR_NOERROR: u32 = 0;

        #[link(name = "winmm")]
        unsafe extern "system" {
            fn timeBeginPeriod(period: u32) -> u32;
        }

        if unsafe { timeBeginPeriod(period_ms) } == TIMERR_NOERROR {
            Self(Some(period_ms))
        } else {
            eprintln!("Could not set Windows timer resolution to {period_ms} ms");
            Self(None)
        }
    }
}

#[cfg(windows)]
impl Drop for TimerResolutionGuard {
    fn drop(&mut self) {
        #[link(name = "winmm")]
        unsafe extern "system" {
            fn timeEndPeriod(period: u32) -> u32;
        }

        if let Some(period_ms) = self.0 {
            let _ = unsafe { timeEndPeriod(period_ms) };
        }
    }
}

#[cfg(windows)]
fn raise_process_priority() {
    use std::ffi::c_void;

    const HIGH_PRIORITY_CLASS: u32 = 0x0000_0080;
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetCurrentProcess() -> *mut c_void;
        fn SetPriorityClass(process: *mut c_void, priority_class: u32) -> i32;
    }

    // Windows supplies a pseudo-handle for this process. It does not need closing.
    if unsafe { SetPriorityClass(GetCurrentProcess(), HIGH_PRIORITY_CLASS) } == 0 {
        eprintln!(
            "Could not raise process priority: {}",
            io::Error::last_os_error()
        );
    }
}

fn receive(
    socket: &UdpSocket,
    pad: &mut Gamepad,
    feedback: &Mutex<Feedback>,
    running: &AtomicBool,
    mut monitor: Monitor<'_>,
) -> Result<(), Box<dyn Error>> {
    let mut buffer = [0; 65_536];
    let mut session = Session::default();

    while running.load(Ordering::Relaxed) {
        let datagram = socket.recv_from(&mut buffer);
        let now = Instant::now();
        if let Some(neutral) = session.expire(now) {
            feedback
                .lock()
                .expect("feedback lock poisoned")
                .set_peer(None);
            pad.update(neutral)?;
            monitor.connection_changed(now, Some("timeout 1.5s"));
        }

        match datagram {
            Ok((len, from)) => {
                if let Some(packet) = Packet::decode(&buffer[..len]) {
                    if let Packet::Ping(payload) = packet {
                        let _ = socket.send_to(&protocol::pong(payload), from);
                    }
                    let previous_peer = session.peer();
                    if session.route(from, &packet) {
                        if session.peer() != previous_peer {
                            feedback
                                .lock()
                                .expect("feedback lock poisoned")
                                .set_peer(session.peer());
                            monitor.connection_changed(now, previous_peer.map(|_| "port takeover"));
                        }
                        match packet {
                            Packet::State { seq, state } => {
                                monitor.record_arrival(now);
                                if session.accept_state(seq, now) {
                                    pad.update(state)?;
                                } else {
                                    monitor.drops += 1;
                                }
                            }
                            Packet::Ping(_) => session.keep_alive(now),
                            Packet::Disconnect => {
                                feedback
                                    .lock()
                                    .expect("feedback lock poisoned")
                                    .set_peer(None);
                                pad.update(session.disconnect())?;
                                monitor.connection_changed(now, Some("BY"));
                            }
                        }
                    }
                }
            }
            Err(error) if transient_udp_error(&error) => {}
            Err(error) => return Err(error.into()),
        }
        monitor.publish(now, session.peer());
    }
    Ok(())
}

pub(crate) fn transient_udp_error(error: &io::Error) -> bool {
    matches!(
        error.kind(),
        io::ErrorKind::WouldBlock
            | io::ErrorKind::TimedOut
            | io::ErrorKind::Interrupted
            | io::ErrorKind::ConnectionReset
    )
}

#[derive(Clone, Copy, Default)]
struct Status {
    peer: Option<SocketAddr>,
    reason: Option<&'static str>,
    hz: usize,
    gaps: Option<[Duration; 3]>,
    drops: u64,
}

struct Monitor<'a> {
    status: &'a Mutex<Status>,
    terminal: &'a thread::Thread,
    arrivals: VecDeque<(Instant, Option<Duration>)>,
    gaps: Vec<Duration>,
    last_arrival: Option<Instant>,
    next_update: Instant,
    reason: Option<&'static str>,
    drops: u64,
}

impl<'a> Monitor<'a> {
    fn new(status: &'a Mutex<Status>, terminal: &'a thread::Thread) -> Self {
        Self {
            status,
            terminal,
            arrivals: VecDeque::with_capacity(512),
            gaps: Vec::with_capacity(512),
            last_arrival: None,
            next_update: Instant::now() + STATUS_INTERVAL,
            reason: None,
            drops: 0,
        }
    }

    fn connection_changed(&mut self, now: Instant, reason: Option<&'static str>) {
        self.arrivals.clear();
        self.last_arrival = None;
        self.reason = reason.or(self.reason);
        self.next_update = now;
    }

    fn record_arrival(&mut self, now: Instant) {
        let gap = self
            .last_arrival
            .replace(now)
            .map(|last| now.duration_since(last));
        self.arrivals.push_back((now, gap));
    }

    fn publish(&mut self, now: Instant, peer: Option<SocketAddr>) {
        if now < self.next_update {
            return;
        }
        self.next_update = now + STATUS_INTERVAL;
        while self
            .arrivals
            .front()
            .is_some_and(|(arrival, _)| now - *arrival >= STATUS_WINDOW)
        {
            self.arrivals.pop_front();
        }
        self.gaps.clear();
        self.gaps
            .extend(self.arrivals.iter().filter_map(|(_, gap)| *gap));
        let status = Status {
            peer,
            reason: self.reason,
            hz: self.arrivals.len(),
            gaps: gap_percentiles(&mut self.gaps),
            drops: self.drops,
        };
        *self.status.lock().expect("status lock poisoned") = status;
        self.terminal.unpark();
    }
}

fn gap_percentiles(gaps: &mut [Duration]) -> Option<[Duration; 3]> {
    let max = gaps.len().checked_sub(1)?;
    gaps.sort_unstable();
    let rank = |percent: usize| (gaps.len() * percent).div_ceil(100) - 1;
    Some([gaps[rank(50)], gaps[rank(95)], gaps[max]])
}

fn show_status(running: &AtomicBool, feedback: &Mutex<Feedback>, status: &Mutex<Status>) {
    let mut stdout = io::stdout();
    let terminal = stdout.is_terminal();
    let mut last_connection = None;
    let mut width = 0;

    while running.load(Ordering::Relaxed) {
        let Status {
            peer,
            reason,
            hz,
            gaps,
            drops,
        } = *status.lock().expect("status lock poisoned");
        let connection = (peer, reason);
        let (large, small) = {
            let feedback = feedback.lock().expect("feedback lock poisoned");
            if feedback.peer == peer {
                feedback.motors
            } else {
                (0, 0)
            }
        };
        if terminal || last_connection != Some(connection) {
            let client = if peer.is_some() {
                "Connected"
            } else {
                "Waiting"
            };
            let reason = reason.unwrap_or("-");
            let gaps = gaps.map_or_else(
                || "-/-/-".into(),
                |gaps| {
                    let [p50, p95, max] = gaps.map(|gap| gap.as_secs_f64() * 1_000.0);
                    format!("{p50:.1}/{p95:.1}/{max:.1}")
                },
            );
            let line = format!(
                "{client} | {hz} Hz | Gap p50/p95/max {gaps} ms | Drops {drops} | Rumble L/S {large}/{small} | Last {reason}"
            );
            let result = if terminal {
                width = width.max(line.len());
                write!(stdout, "\r{line:<width$}").and_then(|()| stdout.flush())
            } else {
                writeln!(stdout, "{line}")
            };
            if result.is_err() {
                break;
            }
            last_connection = Some(connection);
        }
        thread::park();
    }

    if terminal {
        let _ = writeln!(stdout);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gap_percentiles_use_nearest_rank_on_unsorted_samples() {
        assert_eq!(gap_percentiles(&mut []), None);
        let one_gap = Duration::from_micros(4_700);
        assert_eq!(gap_percentiles(&mut [one_gap]), Some([one_gap; 3]));

        let mut gaps: Vec<_> = (1..=20).rev().map(Duration::from_millis).collect();
        assert_eq!(
            gap_percentiles(&mut gaps),
            Some([10, 19, 20].map(Duration::from_millis))
        );
    }

    #[cfg(windows)]
    #[test]
    fn windows_timer_resolution_guard_runs_cleanly() {
        let guard = TimerResolutionGuard::new(1);
        assert_eq!(guard.0, Some(1));
        drop(guard);
    }
}
