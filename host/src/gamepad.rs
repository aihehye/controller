use std::error::Error;
use std::net::{SocketAddr, UdpSocket};
use std::sync::{Arc, Mutex};

use crate::protocol::State;

#[derive(Default)]
pub struct Feedback {
    pub peer: Option<SocketAddr>,
    pub motors: (u8, u8),
    pub test_peer: Option<SocketAddr>,
}

impl Feedback {
    pub fn set_peer(&mut self, peer: Option<SocketAddr>) {
        self.peer = peer;
        self.motors = (0, 0);
    }
}

pub enum Gamepad {
    DryRun,
    #[cfg(windows)]
    Xbox {
        target: vigem_client::XTarget,
        notifications: Option<std::thread::JoinHandle<()>>,
    },
}

impl Gamepad {
    pub fn open(
        dry_run: bool,
        socket: &UdpSocket,
        feedback: Arc<Mutex<Feedback>>,
    ) -> Result<Self, Box<dyn Error>> {
        if dry_run {
            return Ok(Self::DryRun);
        }

        #[cfg(windows)]
        {
            use vigem_client::{Client, TargetId, XTarget};

            let client = Client::connect().map_err(|error| match error {
                vigem_client::Error::BusNotFound => std::io::Error::new(
                    std::io::ErrorKind::NotFound,
                    "ViGEmBus is missing or unavailable. Install with winget install --id Nefarius.ViGEmBus -e or run with --dry-run.",
                ),
                _ => std::io::Error::other(format!(
                    "ViGEmBus connection failed: {error}. Run with --dry-run to test UDP."
                )),
            })?;
            let mut target = XTarget::new(client, TargetId::XBOX360_WIRED);
            target.plugin()?;
            target.wait_ready()?;
            target.update(&vigem_client::XGamepad::default())?;

            let socket = socket.try_clone()?;
            let notifications = target
                .request_notification()?
                .spawn_thread(move |_, event| {
                    let mut feedback = feedback.lock().expect("feedback lock poisoned");
                    if let Some(peer) = feedback.peer {
                        feedback.motors = (event.large_motor, event.small_motor);
                        if feedback.test_peer != Some(peer) {
                            let _ = socket.send_to(
                                &crate::protocol::rumble(event.large_motor, event.small_motor),
                                peer,
                            );
                        }
                    }
                });

            Ok(Self::Xbox {
                target,
                notifications: Some(notifications),
            })
        }

        #[cfg(not(windows))]
        {
            let _ = (socket, feedback);
            Err("Virtual Xbox 360 output requires Windows and ViGEmBus. Use --dry-run.".into())
        }
    }

    pub fn update(&mut self, state: State) -> Result<(), Box<dyn Error>> {
        match self {
            Self::DryRun => {
                let _ = state;
            }
            #[cfg(windows)]
            Self::Xbox { target, .. } => target.update(&vigem_client::XGamepad {
                buttons: vigem_client::XButtons(state.buttons),
                left_trigger: state.lt,
                right_trigger: state.rt,
                thumb_lx: state.lx,
                thumb_ly: state.ly,
                thumb_rx: state.rx,
                thumb_ry: state.ry,
            })?,
        }
        Ok(())
    }
}

#[cfg(windows)]
impl Drop for Gamepad {
    fn drop(&mut self) {
        if let Self::Xbox {
            target,
            notifications,
        } = self
            && target.unplug().is_ok()
            && let Some(thread) = notifications.take()
        {
            let _ = thread.join();
        }
    }
}
