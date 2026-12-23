//! New episodes of the series the viewer follows, told to the desktop: the check is the core's
//! (`bobine_core::episodes`), and the `Notifier` port shows what it finds. The D-Bus side is an
//! adapter behind the port (`dbus`); the tests use a fake.

pub mod dbus;

use std::collections::VecDeque;
use std::future::poll_fn;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::task::{Poll, Waker};
use std::time::Duration;

use bobine::provider::ItemId;
pub use bobine_core::episodes::{Gained, check, now};

/// How often the server is asked for new episodes while Bobine runs.
pub const EVERY: Duration = Duration::from_secs(15 * 60);

/// What a click on a notification opens: the episode, on its series' page.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Open {
    /// The account it was told to (`<server id>/<user id>`): another one signed in since has no
    /// page for it.
    pub account: String,
    pub series: ItemId,
    pub season: ItemId,
    pub episode: ItemId,
}

/// What the desktop shows: built from the server's names and a local file only, never from an
/// address, which may carry a token.
#[derive(Clone, Debug, PartialEq)]
pub struct Notification {
    /// The series' name.
    pub summary: String,
    /// "S1 · E4 is available", "3 new episodes".
    pub body: String,
    /// The series' poster, written to the cache.
    pub icon: Option<PathBuf>,
    pub open: Open,
}

/// The port: whatever shows a notification to the desktop.
pub trait Notifier {
    /// Shows `notification`; a click on it comes back through `clicks`.
    fn notify(&mut self, notification: &Notification);
    /// Where the clicks come, whichever notification they were on.
    fn clicks(&self) -> Clicks;
}

/// The clicks on the notifications, from whatever thread hears them, to the window's, which
/// waits for them without asking again and again.
#[derive(Clone, Default)]
pub struct Clicks(Arc<Mutex<Inbox>>);

#[derive(Default)]
struct Inbox {
    heard: VecDeque<Open>,
    waiting: Option<Waker>,
}

impl Clicks {
    pub fn push(&self, open: Open) {
        let mut inbox = self.0.lock().unwrap();
        inbox.heard.push_back(open);
        if let Some(waker) = inbox.waiting.take() {
            waker.wake();
        }
    }

    /// The next click, oldest first.
    pub async fn next(&self) -> Open {
        poll_fn(|cx| {
            let mut inbox = self.0.lock().unwrap();
            match inbox.heard.pop_front() {
                Some(open) => Poll::Ready(open),
                None => {
                    inbox.waiting = Some(cx.waker().clone());
                    Poll::Pending
                }
            }
        })
        .await
    }
}

#[cfg(test)]
pub mod fake {
    //! A notifier that shows nothing: it records what it is given; a test clicks through its
    //! `clicks`.

    use std::cell::RefCell;
    use std::rc::Rc;

    use super::*;

    #[derive(Default, Clone)]
    pub struct FakeNotifier {
        pub shown: Rc<RefCell<Vec<Notification>>>,
        pub clicks: Clicks,
    }

    impl Notifier for FakeNotifier {
        fn notify(&mut self, notification: &Notification) {
            self.shown.borrow_mut().push(notification.clone());
        }

        fn clicks(&self) -> Clicks {
            self.clicks.clone()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_click_heard_before_anyone_waits_is_kept() {
        let clicks = Clicks::default();
        let open = |n: &str| Open {
            account: "server-1/user-1".into(),
            series: ItemId(n.into()),
            season: ItemId("s".into()),
            episode: ItemId("e".into()),
        };
        clicks.push(open("a"));
        clicks.push(open("b"));
        assert_eq!(zbus::block_on(clicks.next()), open("a"));
        assert_eq!(zbus::block_on(clicks.next()), open("b"));
    }
}
