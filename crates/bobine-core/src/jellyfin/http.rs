//! The requests to a Jellyfin server: the `Authorization` header that names the client and carries
//! the token, and errors told without the URL (the address, and the token of a stream URL).

use crate::provider::{ClockOffset, ProviderError, Token};
use serde::Serialize;
use serde::de::DeserializeOwned;
use std::sync::{Mutex, PoisonError};
use std::time::{Duration, Instant, SystemTime};
use ureq::http::Response;
use ureq::unversioned::resolver::DefaultResolver;
use ureq::unversioned::transport::{
    Buffers, ConnectionDetails, Connector, DefaultConnector, NextTimeout, Transport,
};

const TIMEOUT: Duration = Duration::from_secs(15);
/// The server may convert an image before answering (a person's photo): it gets longer than an
/// API call, which must stay quick to report an unreachable server.
const IMAGE_TIMEOUT: Duration = Duration::from_secs(60);
/// How long a download may receive nothing before it is given up.
const IDLE_LIMIT: Duration = Duration::from_secs(30);
pub(crate) const CLIENT: &str = "Bobine";
/// How many redirects within the server's host [`Http::landing`] follows.
const LANDING_HOPS: usize = 8;

/// The device this installation is to the server.
#[derive(Debug, Clone)]
pub struct Device {
    /// Stable per installation: the server keys its sessions by it.
    pub id: String,
    pub name: String,
}

/// Bounds every wait for the server's bytes to `.0`, whatever the request's own timeouts leave.
#[derive(Debug)]
struct IdleLimit(Duration);

impl<In: Transport> Connector<In> for IdleLimit {
    type Out = Idle<In>;

    fn connect(
        &self,
        _: &ConnectionDetails,
        chained: Option<In>,
    ) -> Result<Option<Self::Out>, ureq::Error> {
        Ok(chained.map(|inner| Idle {
            inner,
            limit: self.0,
        }))
    }
}

#[derive(Debug)]
struct Idle<T> {
    inner: T,
    limit: Duration,
}

impl<T: Transport> Transport for Idle<T> {
    fn buffers(&mut self) -> &mut dyn Buffers {
        self.inner.buffers()
    }

    fn transmit_output(&mut self, amount: usize, timeout: NextTimeout) -> Result<(), ureq::Error> {
        self.inner.transmit_output(amount, timeout)
    }

    fn await_input(&mut self, timeout: NextTimeout) -> Result<bool, ureq::Error> {
        let limit = NextTimeout {
            after: self.limit.into(),
            reason: ureq::Timeout::RecvBody,
        };
        let sooner = if timeout.after < limit.after {
            timeout
        } else {
            limit
        };
        self.inner.await_input(sooner)
    }

    fn is_open(&mut self) -> bool {
        self.inner.is_open()
    }

    fn is_tls(&self) -> bool {
        self.inner.is_tls()
    }
}

/// A Jellyfin server at one address, with or without a token.
pub struct Http {
    agent: ureq::Agent,
    /// Follows no redirect: where the server's addresses land ([`Http::landing`]).
    unfollowing: ureq::Agent,
    /// Gives up on a wait for the server's bytes that lasts too long, which `agent` does not.
    downloads: ureq::Agent,
    image_timeout: Duration,
    base: String,
    device: Device,
    token: Option<Token>,
    /// The server's clock against the machine's, from the last answer with a date to trust.
    clock: Mutex<Option<ClockOffset>>,
}

/// A server address as typed, trimmed and without its final slashes, when it can be one.
pub fn normalize_address(typed: &str) -> Result<String, ProviderError> {
    let address = typed.trim().trim_end_matches('/');
    let host = address
        .strip_prefix("https://")
        .or_else(|| address.strip_prefix("http://"))
        .ok_or(ProviderError::InvalidAddress)?;
    if host.is_empty() || host.contains(char::is_whitespace) {
        return Err(ProviderError::InvalidAddress);
    }
    Ok(address.to_string())
}

/// Percent-encodes everything but the unreserved characters, for a value in a URL.
pub fn encode(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for b in value.bytes() {
        if b.is_ascii_alphanumeric() || b"-._~".contains(&b) {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// What failed in words, without the URL that `ureq`'s own messages carry.
pub(crate) fn transport(what: &str, e: ureq::Error) -> ProviderError {
    let why = match e {
        ureq::Error::Io(io) => io.kind().to_string(),
        ureq::Error::Timeout(_) => "timed out".to_string(),
        ureq::Error::HostNotFound => "host not found".to_string(),
        ureq::Error::ConnectionFailed => "connection failed".to_string(),
        ureq::Error::Tls(why) => format!("TLS: {why}"),
        ureq::Error::Rustls(tls) => format!("TLS: {tls}"),
        _ => "the request failed".to_string(),
    };
    ProviderError::Unreachable(format!("{what}: {why}"))
}

/// The time of an HTTP `Date` header, in the one format a server sends (`Sun, 06 Nov 1994
/// 08:49:37 GMT`); none for any other.
fn http_date(text: &str) -> Option<SystemTime> {
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    let (_weekday, rest) = text.split_once(", ")?;
    let [day, month, year, time, "GMT"] = rest.split(' ').collect::<Vec<_>>()[..] else {
        return None;
    };
    let month = MONTHS.iter().position(|name| *name == month)? + 1;
    super::dto::time_of(&format!("{year}-{month:02}-{day}T{time}Z"))
}

fn status(code: u16) -> ProviderError {
    match code {
        // Only 401 says the token is no longer good; 403 is this user refused one thing.
        401 => ProviderError::SessionExpired,
        403 => ProviderError::Forbidden,
        404 => ProviderError::NotFound,
        _ => ProviderError::Server(code),
    }
}

impl Http {
    pub fn new(base: String, device: Device, token: Option<Token>) -> Self {
        Self::with_timeouts(base, device, token, TIMEOUT, IMAGE_TIMEOUT, IDLE_LIMIT)
    }

    fn with_timeouts(
        base: String,
        device: Device,
        token: Option<Token>,
        timeout: Duration,
        image_timeout: Duration,
        idle_limit: Duration,
    ) -> Self {
        let config = ureq::Agent::config_builder()
            .timeout_global(Some(timeout))
            .http_status_as_error(false)
            .user_agent(format!("{CLIENT}/{}", crate::VERSION))
            .build();
        // ureq's timeouts are per phase, a body's one is on the whole of it: a body that stalls
        // is bounded only by a limit on each wait for input.
        let downloads = ureq::Agent::with_parts(
            config.clone(),
            DefaultConnector::new().chain(IdleLimit(idle_limit)),
            DefaultResolver::default(),
        );
        let unfollowing = ureq::Agent::config_builder()
            .timeout_global(Some(timeout))
            .http_status_as_error(false)
            .max_redirects(0)
            .user_agent(format!("{CLIENT}/{}", crate::VERSION))
            .build()
            .into();
        Self {
            agent: config.into(),
            unfollowing,
            downloads,
            image_timeout,
            base,
            device,
            token,
            clock: Mutex::new(None),
        }
    }

    pub fn base(&self) -> &str {
        &self.base
    }

    /// See [`crate::provider::MediaServer::landing`]: a `HEAD` at each step, with the token in
    /// its header as every request to the server, asked only of the server's host: the first
    /// address is checked against the server's, each redirect against the step before
    /// ([`within`], which never steps down to http).
    pub fn landing(&self, address: &str, until: Instant) -> String {
        let mut at = address.to_owned();
        if within(&self.base, address).is_none() {
            return at;
        }
        for _ in 0..LANDING_HOPS {
            let left = until.saturating_duration_since(Instant::now());
            if left.is_zero() {
                break;
            }
            let asked = self
                .unfollowing
                .head(&at)
                .header("Authorization", &self.authorization())
                .config()
                .timeout_global(Some(left))
                .build()
                .call();
            let Ok(answer) = asked else {
                break;
            };
            if !answer.status().is_redirection() {
                break;
            }
            let next = answer
                .headers()
                .get("location")
                .and_then(|location| location.to_str().ok())
                .and_then(|location| within(&at, location));
            match next {
                Some(next) => at = next,
                None => break,
            }
        }
        at
    }

    /// Whether the absolute `address` is on the server's own host ([`within`]).
    pub fn hosts(&self, address: &str) -> bool {
        within(&self.base, address).is_some()
    }

    pub fn device(&self) -> &Device {
        &self.device
    }

    pub fn token(&self) -> Option<&Token> {
        self.token.as_ref()
    }

    /// How far the server's clock is from the machine's, as the last API answer that gave a date
    /// to trust said. An answer without one says nothing of the clock: the last reading stays.
    pub fn clock_offset(&self) -> Option<ClockOffset> {
        *self.clock.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// `MediaBrowser Client="Bobine", Device=…, DeviceId=…, Version=…[, Token=…]`.
    fn authorization(&self) -> String {
        let quoted = |s: &str| s.replace(['"', ','], "");
        let mut header = format!(
            "MediaBrowser Client=\"{CLIENT}\", Device=\"{}\", DeviceId=\"{}\", Version=\"{}\"",
            quoted(&self.device.name),
            quoted(&self.device.id),
            crate::VERSION,
        );
        if let Some(token) = &self.token {
            header.push_str(&format!(", Token=\"{}\"", token.expose_secret()));
        }
        header
    }

    fn url(&self, path: &str, query: &[(&str, String)]) -> String {
        let mut url = format!("{}{path}", self.base);
        for (i, (key, value)) in query.iter().enumerate() {
            url.push(if i == 0 { '?' } else { '&' });
            url.push_str(key);
            url.push('=');
            url.push_str(&encode(value));
        }
        url
    }

    /// An answer of the API itself, whose `Date` is read for the server's clock. Images, tiles
    /// and files are not: a cache in front of the server can answer them with the date it kept
    /// them, hours old.
    fn answered(
        &self,
        what: &str,
        sent: Result<Response<ureq::Body>, ureq::Error>,
    ) -> Result<Response<ureq::Body>, ProviderError> {
        let response = sent.map_err(|e| transport(what, e))?;
        let date = response
            .headers()
            .get("date")
            .and_then(|date| date.to_str().ok());
        if let Some(offset) =
            date.and_then(|date| ClockOffset::between(http_date(date)?, SystemTime::now()))
        {
            *self.clock.lock().unwrap_or_else(PoisonError::into_inner) = Some(offset);
        }
        Self::checked(what, Ok(response))
    }

    fn checked(
        what: &str,
        sent: Result<Response<ureq::Body>, ureq::Error>,
    ) -> Result<Response<ureq::Body>, ProviderError> {
        let response = sent.map_err(|e| transport(what, e))?;
        let code = response.status().as_u16();
        if (200..300).contains(&code) {
            Ok(response)
        } else {
            Err(status(code))
        }
    }

    fn json<T: DeserializeOwned>(
        what: &str,
        mut response: Response<ureq::Body>,
    ) -> Result<T, ProviderError> {
        response
            .body_mut()
            .read_json()
            .map_err(|_| ProviderError::BadAnswer(format!("{what}: not the expected JSON")))
    }

    pub fn get<T: DeserializeOwned>(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
    ) -> Result<T, ProviderError> {
        let sent = self
            .agent
            .get(&self.url(path, query))
            .header("Authorization", &self.authorization())
            .call();
        Self::json(what, self.answered(what, sent)?)
    }

    /// An image, which gets the longer image timeout.
    pub fn get_bytes(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
    ) -> Result<Vec<u8>, ProviderError> {
        let sent = self
            .agent
            .get(&self.url(path, query))
            .header("Authorization", &self.authorization())
            .config()
            .timeout_global(Some(self.image_timeout))
            .build()
            .call();
        Self::checked(what, sent)?
            .body_mut()
            .with_config()
            .limit(32 * 1024 * 1024)
            .read_to_vec()
            .map_err(|e| transport(what, e))
    }

    /// A file to download, from the headers given (`Range`, `If-Range`): its answer, the body
    /// not read yet. No time limit on the whole, a film takes what it takes; only on the wait for
    /// the server's answer, and on each wait for the next bytes of the body.
    pub fn download(
        &self,
        what: &str,
        path: &str,
        headers: &[(&str, &str)],
    ) -> Result<Response<ureq::Body>, ProviderError> {
        let mut request = self
            .downloads
            .get(&self.url(path, &[]))
            .header("Authorization", &self.authorization())
            // The file as it is, not compressed on the way: its length is then the bytes written.
            .header("Accept-Encoding", "identity");
        for (name, value) in headers {
            request = request.header(*name, *value);
        }
        let sent = request
            .config()
            .timeout_global(None)
            .timeout_connect(Some(TIMEOUT))
            .timeout_recv_response(Some(TIMEOUT))
            .build()
            .call();
        Self::checked(what, sent)
    }

    /// Posts a JSON body; the answer is read as JSON.
    pub fn post<B: Serialize, T: DeserializeOwned>(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
        body: &B,
    ) -> Result<T, ProviderError> {
        Self::json(what, self.post_raw(what, path, query, body)?)
    }

    /// Posts a JSON body; the answer, often empty, is not read.
    pub fn send<B: Serialize>(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
        body: &B,
    ) -> Result<(), ProviderError> {
        self.post_raw(what, path, query, body).map(drop)
    }

    fn post_raw<B: Serialize>(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
        body: &B,
    ) -> Result<Response<ureq::Body>, ProviderError> {
        let sent = self
            .agent
            .post(&self.url(path, query))
            .header("Authorization", &self.authorization())
            .send_json(body);
        self.answered(what, sent)
    }

    /// Posts without a body; the answer is not read.
    pub fn post_empty(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
    ) -> Result<(), ProviderError> {
        let sent = self
            .agent
            .post(&self.url(path, query))
            .header("Authorization", &self.authorization())
            .send_empty();
        self.answered(what, sent).map(drop)
    }

    pub fn delete(
        &self,
        what: &str,
        path: &str,
        query: &[(&str, String)],
    ) -> Result<(), ProviderError> {
        let sent = self
            .agent
            .delete(&self.url(path, query))
            .header("Authorization", &self.authorization())
            .call();
        self.answered(what, sent).map(drop)
    }
}

/// `location`, a redirect's from `from`, as an address, when it stays on `from`'s host: the same
/// host and port, or the same host moved from http to https on their own ports, as a proxy sends
/// every visitor to https. Never down from https to http, nor to a path relative to `from`'s.
fn within(from: &str, location: &str) -> Option<String> {
    let from: ureq::http::Uri = from.parse().ok()?;
    let to = if location.starts_with('/') && !location.starts_with("//") {
        format!("{}://{}{location}", from.scheme_str()?, from.authority()?)
    } else {
        location.to_owned()
    };
    let origin = |uri: &ureq::http::Uri| {
        let scheme = uri.scheme_str()?.to_ascii_lowercase();
        let port = match (uri.port_u16(), scheme.as_str()) {
            (Some(port), _) => port,
            (None, "http") => 80,
            (None, "https") => 443,
            _ => return None,
        };
        Some((scheme, uri.host()?.to_ascii_lowercase(), port))
    };
    let (was, now) = (origin(&from)?, origin(&to.parse().ok()?)?);
    let upgraded = was.0 == "http" && was.2 == 80 && now.0 == "https" && now.2 == 443;
    (was.1 == now.1 && (was == now || upgraded)).then_some(to)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_redirect_within_the_server_s_host_is_followed() {
        let at = "http://media.invalid:8096/Videos/1/stream?static=true";
        assert_eq!(
            within(at, "/proxied/stream?static=true").as_deref(),
            Some("http://media.invalid:8096/proxied/stream?static=true")
        );
        assert_eq!(
            within(at, "http://MEDIA.invalid:8096/landed").as_deref(),
            Some("http://MEDIA.invalid:8096/landed")
        );
        // Up to https on its own port, as a proxy sends every visitor.
        assert_eq!(
            within("http://media.invalid/a", "https://media.invalid/a").as_deref(),
            Some("https://media.invalid/a")
        );
        assert_eq!(
            within("https://media.invalid/a", "http://media.invalid/a"),
            None
        );
        assert_eq!(within(at, "http://media.invalid:9000/a"), None);
        assert_eq!(within(at, "http://elsewhere.invalid:8096/a"), None);
        assert_eq!(within(at, "//elsewhere.invalid/a"), None);
        assert_eq!(
            within(at, "http://media.invalid:8096@elsewhere.invalid/a"),
            None
        );
        assert_eq!(within(at, "stream2"), None);
    }

    #[test]
    fn a_slow_image_still_arrives_after_the_api_timeout() {
        use crate::jellyfin::fake::{FakeServer, IMAGE, TOKEN};
        let fake = FakeServer::start();
        fake.state.lock().unwrap().image_delay = Duration::from_millis(1500);
        let device = Device {
            id: "device".into(),
            name: "Test".into(),
        };
        let token = Some(Token::new(TOKEN.into()));
        let path = "/Items/f0000000000000000000000000000001/Images/Primary";
        let http = Http::with_timeouts(
            fake.url.clone(),
            device.clone(),
            token.clone(),
            Duration::from_secs(1),
            Duration::from_secs(10),
            IDLE_LIMIT,
        );
        assert_eq!(http.get_bytes("image", path, &[]).unwrap(), IMAGE);
        // Not forever: an image still takes at most its own timeout.
        let http = Http::with_timeouts(
            fake.url.clone(),
            device,
            token,
            Duration::from_secs(10),
            Duration::from_secs(1),
            IDLE_LIMIT,
        );
        assert!(matches!(
            http.get_bytes("image", path, &[]),
            Err(ProviderError::Unreachable(_))
        ));
    }

    #[test]
    fn a_body_that_stalls_fails_instead_of_hanging() {
        use crate::jellyfin::fake::{FakeServer, SOURCE, TOKEN};
        use std::io::Read;
        let fake = FakeServer::start();
        fake.state.lock().unwrap().stall_body = true;
        let device = Device {
            id: "device".into(),
            name: "Test".into(),
        };
        let http = Http::with_timeouts(
            fake.url.clone(),
            device,
            Some(Token::new(TOKEN.into())),
            TIMEOUT,
            IMAGE_TIMEOUT,
            Duration::from_millis(300),
        );
        let path = &format!("/Items/{SOURCE}/Download");
        let started = std::time::Instant::now();
        let mut response = http.download("download", path, &[]).unwrap();
        let mut body = Vec::new();
        let read = response.body_mut().as_reader().read_to_end(&mut body);
        assert!(read.is_err(), "a stalled body is not a whole one");
        assert!(
            started.elapsed() < Duration::from_millis(1500),
            "given up after the idle limit, not when the server lets go: {:?}",
            started.elapsed()
        );
    }

    #[test]
    fn a_date_header_is_read_only_in_its_own_format() {
        let noon = std::time::UNIX_EPOCH + Duration::from_secs(1_792_238_400);
        assert_eq!(http_date("Sat, 17 Oct 2026 12:00:00 GMT"), Some(noon));
        for wrong in [
            "",
            "Sat, 17 Oct 2026 12:00:00",
            "Sat, 17 Okt 2026 12:00:00 GMT",
            "Sat, 7 Oct 2026 12:00:00 GMT",
            "Sat, 17 Oct 2026 25:00:00 GMT",
            "Saturday, 17-Oct-26 12:00:00 GMT",
        ] {
            assert_eq!(http_date(wrong), None, "{wrong}");
        }
    }

    #[test]
    fn an_address_is_trimmed_and_needs_a_scheme_and_a_host() {
        assert_eq!(
            normalize_address(" https://media.example.invalid:8096/ "),
            Ok("https://media.example.invalid:8096".to_string())
        );
        assert_eq!(
            normalize_address("media.example.invalid"),
            Err(ProviderError::InvalidAddress)
        );
        assert_eq!(
            normalize_address("http://"),
            Err(ProviderError::InvalidAddress)
        );
    }
}
