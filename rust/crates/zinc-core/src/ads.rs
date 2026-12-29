//! Ad and tracker blocking for the in-app Browser, on Brave's `adblock` engine.
//!
//! Filter lists are public text files (EasyList and EasyPrivacy syntax) from the network, so they
//! are untrusted: they can only name requests to refuse and elements to hide. Scripts that a list
//! asks to run in a page, and replacement files, are not supported, so a list can never add code.
//!
//! The caller decides what is asked: the app never asks about a page itself, nor about a request
//! that looks like the video the person came for.

use adblock::lists::{FilterSet, ParseOptions, RuleTypes};
use adblock::request::Request;
use adblock::Engine;
use std::collections::HashSet;

use crate::error::{CoreError, Result};

/// Largest single list (EasyList is about 2 MB).
pub const MAX_LIST_BYTES: usize = 16 * 1024 * 1024;
/// Most selectors returned for one page or one lookup.
const MAX_SELECTORS: usize = 5_000;
/// Longest selector passed on.
const MAX_SELECTOR: usize = 1_000;

/// What a page asks for. WebView doesn't always say; then it is [`RequestKind::Unknown`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RequestKind {
    Frame,
    Script,
    Stylesheet,
    Image,
    Font,
    Media,
    Fetch,
    Popup,
    Unknown,
}

impl RequestKind {
    /// The engine's names. A request of unknown kind is nearly always a script or a fetch.
    const fn names(self) -> &'static [&'static str] {
        match self {
            Self::Frame => &["subdocument"],
            Self::Script => &["script"],
            Self::Stylesheet => &["stylesheet"],
            Self::Image => &["image"],
            Self::Font => &["font"],
            Self::Media => &["media"],
            Self::Fetch => &["xmlhttprequest"],
            Self::Popup => &["popup"],
            Self::Unknown => &["script", "xmlhttprequest"],
        }
    }
}

/// What to hide on one page.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PageRules {
    /// CSS selectors to hide at once.
    pub hide: Vec<String>,
    /// Selectors the page is excepted from: pass them back to [`AdFilter::hide_for`].
    pub exceptions: Vec<String>,
    /// Whether the page's classes and ids should be looked up with [`AdFilter::hide_for`].
    pub look_up: bool,
}

/// A loaded set of filter lists. Building one takes a moment; asking it is fast and safe from any
/// thread.
pub struct AdFilter {
    engine: Engine,
}

impl std::fmt::Debug for AdFilter {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AdFilter").finish_non_exhaustive()
    }
}

impl AdFilter {
    /// Builds a filter from the text of its lists.
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for a list over [`MAX_LIST_BYTES`] or without any rule
    /// (a login page or an error page instead of a list).
    pub fn from_lists(lists: &[String]) -> Result<Self> {
        crate::suffixes::install();
        let mut set = FilterSet::new(false);
        for text in lists {
            check_list(text)?;
            set.add_filter_list(
                text.clone(),
                ParseOptions {
                    rule_types: RuleTypes::All,
                    ..ParseOptions::default()
                },
            );
        }
        Ok(Self {
            engine: Engine::new_with_filter_set(set),
        })
    }

    /// Loads what [`AdFilter::save`] wrote.
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] if it is damaged or from another version: build it again
    /// from the lists.
    pub fn from_saved(data: &[u8]) -> Result<Self> {
        crate::suffixes::install();
        let mut engine = Engine::default();
        engine
            .deserialize(data)
            .map_err(|_| CoreError::UnsupportedMedia {
                detail: "the saved ad filter can't be read".into(),
            })?;
        Ok(Self { engine })
    }

    /// The built filter, for a quick start next time.
    #[must_use]
    pub fn save(&self) -> Vec<u8> {
        self.engine.serialize()
    }

    /// Whether to refuse `url`, asked for by the page at `page_url`. Unreadable URLs are let through.
    #[must_use]
    pub fn should_block(&self, url: &str, page_url: &str, kind: RequestKind) -> bool {
        kind.names().iter().any(|name| {
            Request::new(url, page_url, name, "get")
                .is_ok_and(|r| self.engine.check_network_request(&r).should_block())
        })
    }

    /// What to hide on the page at `url`.
    #[must_use]
    pub fn page_rules(&self, url: &str) -> PageRules {
        let found = self.engine.url_cosmetic_resources(url);
        PageRules {
            hide: usable(found.hide_selectors),
            exceptions: found.exceptions.into_iter().collect(),
            look_up: !found.generichide,
        }
    }

    /// The selectors to hide among elements with these classes and ids.
    #[must_use]
    pub fn hide_for(
        &self,
        classes: &[String],
        ids: &[String],
        exceptions: Vec<String>,
    ) -> Vec<String> {
        let exceptions: HashSet<String> = exceptions.into_iter().collect();
        usable(
            self.engine
                .hidden_class_id_selectors(classes, ids, &exceptions),
        )
    }
}

/// Selectors that can only ever be a selector: nothing that could end the rule they go into.
fn usable(found: impl IntoIterator<Item = String>) -> Vec<String> {
    let mut out: Vec<String> = found
        .into_iter()
        .filter(|s| s.len() <= MAX_SELECTOR && !s.contains(['{', '}', '<', '@', ';']))
        .take(MAX_SELECTORS)
        .collect();
    out.sort_unstable();
    out
}

/// Refuses what isn't a filter list.
///
/// # Errors
/// [`CoreError::UnsupportedMedia`].
pub fn check_list(text: &str) -> Result<()> {
    let bad = |why: &str| CoreError::UnsupportedMedia {
        detail: format!("this isn't a filter list: {why}"),
    };
    if text.len() > MAX_LIST_BYTES {
        return Err(bad("it is too large"));
    }
    let start = text.trim_start_matches('\u{FEFF}').trim_start();
    if start.starts_with('<') {
        return Err(bad("it is a web page"));
    }
    let rules = start
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with('!') && !l.starts_with('['))
        .take(10)
        .count();
    if rules == 0 {
        return Err(bad("it has no rules"));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIST: &str = "[Adblock Plus 2.0]\n! Title: Test\n||ads.example^\n||track.example^$third-party\n@@||ads.example/player.js$script,domain=video.example\n/banner/*$image\n||pop.example^$popup\n##.ad-box\n###sponsor\nnews.example##.promo\nshop.example#@#.ad-box\n@@||plain.example^$generichide\nevil.example##.x{color:red}\n";

    fn filter() -> AdFilter {
        AdFilter::from_lists(&[LIST.to_string()]).unwrap()
    }

    #[test]
    fn blocks_by_host_kind_and_party_and_keeps_exceptions() {
        let f = filter();
        let page = "https://video.example/watch";
        assert!(f.should_block("https://ads.example/a.js", page, RequestKind::Image));
        assert!(f.should_block("https://sub.ads.example/a", page, RequestKind::Unknown));
        assert!(!f.should_block("https://ads.example/player.js", page, RequestKind::Script));
        assert!(f.should_block(
            "https://ads.example/player.js",
            "https://other.example/",
            RequestKind::Script
        ));
        assert!(f.should_block("https://track.example/p", page, RequestKind::Fetch));
        assert!(!f.should_block(
            "https://track.example/p",
            "https://track.example/",
            RequestKind::Fetch
        ));
        assert!(f.should_block("https://cdn.example/banner/1.png", page, RequestKind::Image));
        assert!(!f.should_block("https://cdn.example/banner/1.js", page, RequestKind::Script));
        assert!(f.should_block("https://pop.example/x", page, RequestKind::Popup));
        assert!(!f.should_block("https://pop.example/x", page, RequestKind::Script));
    }

    #[test]
    fn unreadable_addresses_are_let_through() {
        let f = filter();
        for (url, page) in [
            ("", "https://a.example/"),
            ("data:image/png;base64,AAAA", "https://a.example/"),
            ("https://ads.example/a", "about:blank"),
            ("nonsense", "nonsense"),
        ] {
            let _ = f.should_block(url, page, RequestKind::Unknown);
        }
        assert!(!f.should_block("", "", RequestKind::Script));
    }

    #[test]
    fn hides_by_page_and_by_class_or_id() {
        let f = filter();
        let news = f.page_rules("https://news.example/a");
        assert_eq!(news.hide, [".promo"]);
        assert!(news.look_up);
        let found = f.hide_for(
            &["ad-box".into(), "story".into()],
            &["sponsor".into()],
            news.exceptions,
        );
        assert_eq!(found, ["#sponsor", ".ad-box"]);

        let shop = f.page_rules("https://shop.example/");
        assert!(f
            .hide_for(&["ad-box".into()], &[], shop.exceptions)
            .is_empty());
        assert!(!f.page_rules("https://plain.example/").look_up);
    }

    #[test]
    fn a_list_cannot_smuggle_css_into_a_page() {
        assert!(filter().page_rules("https://evil.example/").hide.is_empty());
        assert!(usable(["a{}b".to_string(), "c</style>".to_string()]).is_empty());
    }

    #[test]
    fn saved_filters_load_again_and_damaged_ones_are_refused() {
        let f = filter();
        let mut data = f.save();
        let again = AdFilter::from_saved(&data).unwrap();
        assert!(again.should_block(
            "https://ads.example/a",
            "https://video.example/",
            RequestKind::Image
        ));
        let mid = data.len() / 2;
        data[mid] ^= 0xFF;
        assert!(AdFilter::from_saved(&data).is_err());
        assert!(AdFilter::from_saved(&[]).is_err());
        assert!(AdFilter::from_saved(b"not a filter at all, just text").is_err());
    }

    #[test]
    fn pages_and_empty_files_are_not_lists() {
        assert!(check_list("<!DOCTYPE html><html></html>").is_err());
        assert!(check_list("! only\n[a]\n").is_err());
        assert!(check_list("").is_err());
        assert!(check_list("||a.example^").is_ok());
    }

    #[test]
    fn can_be_asked_from_several_threads() {
        fn shared<T: Send + Sync>() {}
        shared::<AdFilter>();
    }
}
