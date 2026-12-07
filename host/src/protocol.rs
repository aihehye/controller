use std::net::SocketAddr;
use std::time::{Duration, Instant};

pub const INPUT_PORT: u16 = 29_870;
pub const DISCOVERY_PORT: u16 = 29_871;
pub const DISCOVERY_PROBE: &[u8; 4] = b"PAD?";
const SEQUENCE_IDLE: Duration = Duration::from_millis(1_000);
const WATCHDOG: Duration = Duration::from_millis(1_500);

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct State {
    pub buttons: u16,
    pub lt: u8,
    pub rt: u8,
    pub lx: i16,
    pub ly: i16,
    pub rx: i16,
    pub ry: i16,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Packet {
    State { seq: u16, state: State },
    Ping([u8; 8]),
    Disconnect,
}

impl Packet {
    pub fn decode(bytes: &[u8]) -> Option<Self> {
        match bytes {
            [
                b'P',
                b'1',
                s0,
                s1,
                b0,
                b1,
                lt,
                rt,
                lx0,
                lx1,
                ly0,
                ly1,
                rx0,
                rx1,
                ry0,
                ry1,
            ] => Some(Self::State {
                seq: u16::from_le_bytes([*s0, *s1]),
                state: State {
                    buttons: u16::from_le_bytes([*b0, *b1]),
                    lt: *lt,
                    rt: *rt,
                    lx: i16::from_le_bytes([*lx0, *lx1]),
                    ly: i16::from_le_bytes([*ly0, *ly1]),
                    rx: i16::from_le_bytes([*rx0, *rx1]),
                    ry: i16::from_le_bytes([*ry0, *ry1]),
                },
            }),
            [b'P', b'G', payload @ ..] => Some(Self::Ping(payload.try_into().ok()?)),
            b"BY" => Some(Self::Disconnect),
            _ => None,
        }
    }
}

pub fn pong(payload: [u8; 8]) -> [u8; 10] {
    let mut bytes = *b"PO\0\0\0\0\0\0\0\0";
    bytes[2..].copy_from_slice(&payload);
    bytes
}

pub fn rumble(large: u8, small: u8) -> [u8; 4] {
    [b'R', b'B', large, small]
}

#[derive(Default)]
pub struct Session {
    peer: Option<SocketAddr>,
    heartbeat: Option<Instant>,
    sequence: Option<(u16, Instant)>,
}

impl Session {
    pub fn peer(&self) -> Option<SocketAddr> {
        self.peer
    }

    pub fn route(&mut self, from: SocketAddr, packet: &Packet) -> bool {
        match self.peer {
            Some(active) if active == from => return true,
            Some(active) if active.ip() != from.ip() || !matches!(packet, Packet::State { .. }) => {
                return false;
            }
            // Reachability probes get a pong, but only controller input claims a slot.
            None if !matches!(packet, Packet::State { .. }) => return false,
            _ => {}
        }
        self.peer = Some(from);
        self.sequence = None;
        true
    }

    pub fn keep_alive(&mut self, now: Instant) {
        self.heartbeat = Some(now);
    }

    pub fn accept_state(&mut self, seq: u16, now: Instant) -> bool {
        self.keep_alive(now);
        if let Some((last_seq, last_state)) = self.sequence
            && now.duration_since(last_state) <= SEQUENCE_IDLE
            && (seq.wrapping_sub(last_seq) as i16) <= 0
        {
            return false;
        }

        self.sequence = Some((seq, now));
        true
    }

    pub fn remaining(&self, now: Instant) -> Option<Duration> {
        self.heartbeat
            .map(|heartbeat| WATCHDOG.saturating_sub(now.duration_since(heartbeat)))
    }

    pub fn expire(&mut self, now: Instant) -> Option<State> {
        self.remaining(now)
            .is_some_and(|remaining| remaining.is_zero())
            .then(|| self.disconnect())
    }

    pub fn disconnect(&mut self) -> State {
        *self = Self::default();
        State::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reachability_ping_does_not_claim_the_controller_slot() {
        let mut session = Session::default();
        let probe = "192.168.1.2:3000".parse().unwrap();
        let phone = "192.168.1.3:3001".parse().unwrap();
        let ping = Packet::Ping([0; 8]);
        assert!(!session.route(probe, &ping));
        assert_eq!(session.peer(), None);
        assert!(session.route(
            phone,
            &Packet::State {
                seq: 0,
                state: State::default()
            }
        ));
        assert!(session.route(phone, &ping));
    }

    #[test]
    fn state_from_new_port_on_same_ip_takes_over_and_resets_sequence() {
        let now = Instant::now();
        let original = "192.168.1.2:3000".parse().unwrap();
        let renewed = "192.168.1.2:3001".parse().unwrap();
        let other_ip = "192.168.1.3:3001".parse().unwrap();
        let mut session = Session::default();
        let state = State::default();
        assert!(session.route(original, &Packet::State { seq: 100, state }));
        assert!(session.accept_state(100, now));
        assert!(!session.route(other_ip, &Packet::State { seq: 1, state }));
        assert!(!session.route(renewed, &Packet::Ping([0; 8])));
        assert!(!session.route(renewed, &Packet::Disconnect));
        assert_eq!(session.peer(), Some(original));
        assert!(session.route(renewed, &Packet::State { seq: 1, state }));
        assert_eq!(session.peer(), Some(renewed));
        assert!(session.accept_state(1, now));
        assert!(!session.route(original, &Packet::Disconnect));
        assert!(!session.accept_state(1, now));
    }

    #[test]
    fn state_decodes_exact_little_endian_layout() {
        let bytes = *b"P1\x34\x12\x0f\xf7\x00\xff\x00\x80\xff\x7f\xfe\xff\x01\x00";
        assert_eq!(
            Packet::decode(&bytes),
            Some(Packet::State {
                seq: 0x1234,
                state: State {
                    buttons: 0xf70f,
                    lt: 0,
                    rt: 255,
                    lx: i16::MIN,
                    ly: i16::MAX,
                    rx: -2,
                    ry: 1,
                },
            })
        );
        assert_eq!(Packet::decode(&bytes[..15]), None);
        assert_eq!(Packet::decode(&[bytes.as_slice(), &[0]].concat()), None);
        assert_eq!(Packet::decode(b"BY"), Some(Packet::Disconnect));
        assert_eq!(Packet::decode(b"BY\0"), None);
    }

    #[test]
    fn sequences_wrap_and_reject_stale_duplicate_and_half_range() {
        let now = Instant::now();
        let mut session = Session::default();
        assert!(session.accept_state(u16::MAX, now));
        assert!(session.accept_state(0, now));
        assert!(session.accept_state(1, now));
        assert!(!session.accept_state(u16::MAX, now));
        assert!(!session.accept_state(1, now));
        assert!(!session.accept_state(0x8001, now));
        assert!(!session.accept_state(0, now + SEQUENCE_IDLE));
        assert!(session.accept_state(0, now + SEQUENCE_IDLE + Duration::from_millis(1)));
    }

    #[test]
    fn ping_pong_preserves_the_timestamp_bytes() {
        let timestamp = 0xff23_4567_89ab_cdef_u64;
        let ping = *b"PG\xef\xcd\xab\x89\x67\x45\x23\xff";
        assert_eq!(
            Packet::decode(&ping),
            Some(Packet::Ping(timestamp.to_le_bytes()))
        );
        assert_eq!(
            pong(timestamp.to_le_bytes()),
            *b"PO\xef\xcd\xab\x89\x67\x45\x23\xff"
        );
        assert_eq!(Packet::decode(&ping[..9]), None);
        assert_eq!(Packet::decode(&[ping.as_slice(), &[0]].concat()), None);
    }

    #[test]
    fn rumble_encodes_large_motor_first() {
        assert_eq!(rumble(255, 17), *b"RB\xff\x11");
        assert_eq!(rumble(0, 0), *b"RB\0\0");
    }

    #[test]
    fn watchdog_renews_on_state_and_ping_then_neutralizes_once() {
        let now = Instant::now();
        let mut session = Session::default();
        assert_eq!(session.expire(now), None);
        assert!(session.accept_state(100, now));
        let ping = now + Duration::from_millis(1_400);
        session.keep_alive(ping);
        assert_eq!(session.expire(now + WATCHDOG), None);
        assert_eq!(session.expire(ping + WATCHDOG), Some(State::default()));
        assert_eq!(session.expire(ping + WATCHDOG), None);
        assert!(session.accept_state(1, ping + WATCHDOG));
        assert_eq!(session.disconnect(), State::default());
        assert!(session.accept_state(0, ping + WATCHDOG));
    }
}
