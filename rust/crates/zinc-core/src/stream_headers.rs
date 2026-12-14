//! Request headers a playlist entry asks for (Batch D4, DL-06; docs/decisions/ADR-0002).
//!
//! Only `User-Agent`, `Referer` and `Origin` exist; header *names* never come from untrusted
//! text. Values are short visible ASCII (no CR/LF/control/non-ASCII: no header injection);
//! `Referer` is an absolute http(s) URL without credentials, `Origin` is `scheme://host[:port]`.

use url::Url;

use crate::error::{CoreError, Result};

/// Longest accepted header value, in bytes.
pub const MAX_HEADER_VALUE: usize = 512;

/// Validated request headers for one stream. Construct with [`StreamHeaders::validated`] (or
/// the lenient [`StreamHeaders::from_hints`] used by the playlist parser).
#[derive(Clone, Default, PartialEq, Eq)]
pub struct StreamHeaders {
    user_agent: Option<String>,
    referer: Option<String>,
    origin: Option<String>,
}

impl StreamHeaders {
    /// Strict: every given value must be valid.
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] naming the first invalid header.
    pub fn validated(
        user_agent: Option<&str>,
        referer: Option<&str>,
        origin: Option<&str>,
    ) -> Result<Self> {
        let check = |name: &str, v: Option<&str>, f: fn(&str) -> Option<String>| match v {
            None => Ok(None),
            Some(v) => f(v).map(Some).ok_or_else(|| CoreError::UnsupportedMedia {
                detail: format!("invalid {name} request header"),
            }),
        };
        Ok(Self {
            user_agent: check("User-Agent", user_agent, clean_user_agent)?,
            referer: check("Referer", referer, clean_referer)?,
            origin: check("Origin", origin, clean_origin)?,
        })
    }

    /// Lenient (playlist text): invalid values are dropped, valid ones kept.
    #[must_use]
    pub fn from_hints(
        user_agent: Option<&str>,
        referer: Option<&str>,
        origin: Option<&str>,
    ) -> Self {
        Self {
            user_agent: user_agent.and_then(clean_user_agent),
            referer: referer.and_then(clean_referer),
            origin: origin.and_then(clean_origin),
        }
    }

    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.user_agent.is_none() && self.referer.is_none() && self.origin.is_none()
    }

    #[must_use]
    pub fn user_agent(&self) -> Option<&str> {
        self.user_agent.as_deref()
    }

    #[must_use]
    pub fn referer(&self) -> Option<&str> {
        self.referer.as_deref()
    }

    #[must_use]
    pub fn origin(&self) -> Option<&str> {
        self.origin.as_deref()
    }

    /// `(name, value)` pairs to send; names are fixed constants.
    #[must_use]
    pub fn pairs(&self) -> Vec<(&'static str, &str)> {
        let mut out = Vec::with_capacity(3);
        if let Some(v) = &self.user_agent {
            out.push(("User-Agent", v.as_str()));
        }
        if let Some(v) = &self.referer {
            out.push(("Referer", v.as_str()));
        }
        if let Some(v) = &self.origin {
            out.push(("Origin", v.as_str()));
        }
        out
    }
}

/// Values can carry tokens: `Debug` names the headers present, never their values.
impl std::fmt::Debug for StreamHeaders {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let names: Vec<&str> = self.pairs().into_iter().map(|(n, _)| n).collect();
        f.debug_struct("StreamHeaders")
            .field("present", &names)
            .finish()
    }
}

/// Visible ASCII (0x20–0x7E), 1..=512 bytes, no leading/trailing space.
fn clean_value(v: &str) -> Option<&str> {
    let ok = !v.is_empty()
        && v.len() <= MAX_HEADER_VALUE
        && v.bytes().all(|b| (0x20..=0x7e).contains(&b))
        && !v.starts_with(' ')
        && !v.ends_with(' ');
    ok.then_some(v)
}

fn clean_user_agent(v: &str) -> Option<String> {
    clean_value(v).map(str::to_string)
}

fn web_url(v: &str) -> Option<Url> {
    let u = Url::parse(clean_value(v)?).ok()?;
    let ok = matches!(u.scheme(), "http" | "https")
        && u.host_str().is_some_and(|h| !h.is_empty())
        && u.username().is_empty()
        && u.password().is_none();
    ok.then_some(u)
}

fn clean_referer(v: &str) -> Option<String> {
    web_url(v).map(|_| v.to_string())
}

fn clean_origin(v: &str) -> Option<String> {
    let u = web_url(v)?;
    let bare =
        (u.path() == "/" || u.path().is_empty()) && u.query().is_none() && u.fragment().is_none();
    // Serialise from the parsed parts so the value is exactly scheme://host[:port].
    bare.then(|| u.origin().ascii_serialization())
        .filter(|o| o != "null")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accepts_plain_values() {
        let h = StreamHeaders::validated(
            Some("Mozilla/5.0 (Linux; Android 14)"),
            Some("https://site.example/watch?v=1"),
            Some("https://site.example"),
        )
        .unwrap();
        assert_eq!(
            h.pairs(),
            vec![
                ("User-Agent", "Mozilla/5.0 (Linux; Android 14)"),
                ("Referer", "https://site.example/watch?v=1"),
                ("Origin", "https://site.example"),
            ]
        );
        assert!(StreamHeaders::validated(None, None, None)
            .unwrap()
            .is_empty());
    }

    #[test]
    fn debug_never_shows_values() {
        let h =
            StreamHeaders::validated(Some("SECRET-UA"), Some("https://s.example/?t=SECRET"), None)
                .unwrap();
        let d = format!("{h:?}");
        assert!(!d.contains("SECRET"), "{d}");
        assert!(d.contains("User-Agent") && d.contains("Referer"), "{d}");
    }

    #[test]
    fn rejects_injection_and_non_ascii() {
        for bad in [
            "a\r\nX-Evil: 1",
            "a\nb",
            "a\rb",
            "tab\there",
            "nul\0",
            "caf\u{e9}",
            "",
            " leading",
            "trailing ",
            "\u{7f}del",
        ] {
            assert!(
                StreamHeaders::validated(Some(bad), None, None).is_err(),
                "{bad:?}"
            );
            assert!(
                StreamHeaders::from_hints(Some(bad), None, None).is_empty(),
                "{bad:?}"
            );
        }
        let long = "a".repeat(MAX_HEADER_VALUE + 1);
        assert!(StreamHeaders::validated(Some(&long), None, None).is_err());
        assert!(StreamHeaders::validated(Some(&"a".repeat(MAX_HEADER_VALUE)), None, None).is_ok());
    }

    #[test]
    fn referer_and_origin_must_be_web_urls() {
        for bad in [
            "ftp://h.example/",
            "javascript:alert(1)",
            "/relative",
            "https://user:pw@h.example/",
            "https://",
            "file:///etc/passwd",
        ] {
            assert!(
                StreamHeaders::validated(None, Some(bad), None).is_err(),
                "{bad}"
            );
            assert!(
                StreamHeaders::validated(None, None, Some(bad)).is_err(),
                "{bad}"
            );
        }
        assert!(StreamHeaders::validated(None, None, Some("https://h.example/path")).is_err());
        assert!(StreamHeaders::validated(None, None, Some("https://h.example/?q")).is_err());
        let h = StreamHeaders::validated(None, None, Some("HTTPS://H.Example:8443")).unwrap();
        assert_eq!(h.origin(), Some("https://h.example:8443"));
    }

    #[test]
    fn hints_keep_the_valid_values_only() {
        let h = StreamHeaders::from_hints(
            Some("Agent/1"),
            Some("not a url"),
            Some("https://o.example"),
        );
        assert_eq!(h.user_agent(), Some("Agent/1"));
        assert_eq!(h.referer(), None);
        assert_eq!(h.origin(), Some("https://o.example"));
    }
}
