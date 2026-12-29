//! A listener that outlives a Wi-Fi drop.

use std::io;
use std::net::SocketAddr;
use std::time::Duration;
use tokio::net::{TcpListener, TcpStream};

/// How often a door that was closed tries to open again: the address is back after a few seconds.
const REOPEN: Duration = Duration::from_millis(500);
/// So many failures in a row mean that the listener is broken, whatever the error says.
const BROKEN_AFTER: u32 = 10;

/// Accepts connections at one address. Android closes every socket of an address that goes away, the
/// listening ones too, so after a Wi-Fi drop of a second nobody would answer the TV any more. A door
/// opens again at the same address and port as soon as the phone has the address back.
pub(crate) struct Door {
    addr: SocketAddr,
    listener: Option<TcpListener>,
    failures: u32,
}

impl Door {
    pub(crate) fn new(listener: TcpListener) -> io::Result<Self> {
        Ok(Self {
            addr: listener.local_addr()?,
            listener: Some(listener),
            failures: 0,
        })
    }

    /// The next connection. Can be cancelled at any time without losing one.
    pub(crate) async fn accept(&mut self) -> (TcpStream, SocketAddr) {
        loop {
            let Some(listener) = &self.listener else {
                tokio::time::sleep(REOPEN).await;
                if let Ok(l) = TcpListener::bind(self.addr).await {
                    log::info!("listening again on {}", self.addr);
                    self.listener = Some(l);
                    self.failures = 0;
                }
                continue;
            };
            match listener.accept().await {
                Ok(connection) => {
                    self.failures = 0;
                    return connection;
                }
                Err(e) => {
                    self.failures += 1;
                    // "Invalid" is what a listener says that was closed from outside.
                    if e.kind() == io::ErrorKind::InvalidInput || self.failures >= BROKEN_AFTER {
                        log::info!("listener on {} was closed ({e})", self.addr);
                        self.listener = None;
                    } else {
                        // Out of file descriptors, for example: don't spin.
                        tokio::time::sleep(Duration::from_millis(100)).await;
                    }
                }
            }
        }
    }
}

#[cfg(all(test, unix))]
pub(crate) mod tests {
    use super::*;
    use std::net::Shutdown;
    use std::os::fd::OwnedFd;

    /// A listener, and a way to close it from outside as Android does.
    pub(crate) async fn closable() -> (TcpListener, impl FnOnce()) {
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        l.set_nonblocking(true).unwrap();
        let same = std::net::TcpStream::from(OwnedFd::from(l.try_clone().unwrap()));
        (TcpListener::from_std(l).unwrap(), move || {
            same.shutdown(Shutdown::Both).unwrap();
        })
    }

    #[tokio::test]
    async fn a_door_closed_from_outside_opens_again_at_the_same_address() {
        let (l, close) = closable().await;
        let addr = l.local_addr().unwrap();
        let mut door = Door::new(l).unwrap();
        let (tx, mut rx) = tokio::sync::mpsc::channel(4);
        tokio::spawn(async move {
            loop {
                let _ = tx.send(door.accept().await.1).await;
            }
        });
        let _first = TcpStream::connect(addr).await.unwrap();
        rx.recv().await.unwrap();
        close();
        assert!(TcpStream::connect(addr).await.is_err(), "really closed");
        let again = tokio::time::timeout(Duration::from_secs(5), async {
            loop {
                if let Ok(s) = TcpStream::connect(addr).await {
                    return s;
                }
                tokio::time::sleep(Duration::from_millis(50)).await;
            }
        });
        let _again = again.await.expect("open again");
        rx.recv().await.unwrap();
    }
}
