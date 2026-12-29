//! Where a site's own name starts, for the ad blocker: `shop.example.co.uk` belongs to `example.co.uk`.
//!
//! The ad-block library can bring its own copy of the public suffix list, but as 860 KB of machine
//! code. This is the same list as text (150 KB, 45 KB in the app file), searched where it lies:
//! nothing is unpacked. The rules around it (`addr`) are the ones the library uses.
//!
//! `suffixes.txt` holds one rule per line, from Mozilla's Public Suffix List (MPL-2.0) as the `psl`
//! crate has it, with the parts turned round and a space for each dot, sorted: `*.ck` is `ck *`, `!www.ck` is
//! `ck !www`. A test compares every rule with that crate; on a new version of it, run
//! `PSL_RULES=<its data/rules.txt> cargo test -p zinc-core suffixes -- --ignored` to write the file again.

use adblock::url_parser::{set_domain_resolver, ResolvesDomain};
use addr::parser::DomainName;
use psl_types::{Info, List, Type};
use std::collections::HashMap;
use std::ops::Range;
use std::sync::{Once, OnceLock};

const RULES: &[u8] = include_bytes!("suffixes.txt");

/// Tells the ad-block library to use this list. Must come before any use of the library.
pub fn install() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        // Only this module sets one, so there can't be another already.
        let _ = set_domain_resolver(Box::new(Suffixes));
    });
}

struct Suffixes;

/// As the library's own resolver does it (adblock 0.14.0, `url_parser/mod.rs`).
impl ResolvesDomain for Suffixes {
    fn get_host_domain(&self, host: &str) -> (usize, usize) {
        if host.is_empty() {
            return (0, 0);
        }
        self.parse_domain_name(host).map_or((0, host.len()), |d| {
            let len = d.root().unwrap_or_else(|| d.suffix()).len();
            (host.len() - len, host.len())
        })
    }

    fn is_public_suffix(&self, domain: &str) -> bool {
        self.parse_domain_name(domain)
            .map_or_else(|_| !domain.contains('.'), |d| d.root().is_none())
    }
}

impl List for Suffixes {
    fn find<'a, T>(&self, mut labels: T) -> Info
    where
        T: Iterator<Item = &'a [u8]>,
    {
        let index = index();
        let Some(top) = labels.next() else {
            return Info { len: 0, typ: None };
        };
        let mut len = top.len();
        let Some(found) = index.tops.get(top) else {
            return unknown(len); // a last part that isn't on the list counts by itself
        };
        let mut info = if found.itself {
            known(len)
        } else {
            unknown(len)
        };
        // The rules below the name read so far, and where in them its next part stands.
        let mut lines = &index.lines[found.below.clone()];
        let mut start = top.len() + 1;
        for label in labels {
            if lines.is_empty() {
                break;
            }
            len += 1 + label.len();
            // Exceptions and "any name" sort before every other name.
            let mut any = false;
            for line in lines {
                match line[start] {
                    b'!' if &line[start + 1..] == label => return known(len - label.len() - 1),
                    b'!' => {}
                    first => {
                        any = first == b'*';
                        break;
                    }
                }
            }
            let end = start + label.len();
            let first = lines.partition_point(|l| l[start..] < *label);
            let below =
                |line: &&[u8]| line.get(start..end) == Some(label) && line.get(end) == Some(&b' ');
            let itself =
                lines.get(first).is_some_and(|l| &l[start..] == label) && !label.starts_with(b"!");
            lines = &lines[first + usize::from(itself)..];
            if itself {
                info = known(len);
            }
            if !lines.first().is_some_and(below) {
                if any && !itself {
                    info = known(len);
                }
                break;
            }
            // As in the crate, a name with rules of its own isn't "any name": *.run.app doesn't
            // cover mtls.run.app, because there is a *.mtls.run.app.
            lines = &lines[..lines.partition_point(|l| below(l))];
            start = end + 1;
        }
        info
    }
}

struct Index {
    lines: Vec<&'static [u8]>,
    tops: HashMap<&'static [u8], Top>,
}

/// The rules of one top-level name.
struct Top {
    /// Whether it is a rule by itself.
    itself: bool,
    /// The lines of all longer rules.
    below: Range<usize>,
}

/// Where each rule stands, found once in a tenth of a millisecond.
fn index() -> &'static Index {
    static INDEX: OnceLock<Index> = OnceLock::new();
    INDEX.get_or_init(|| {
        let mut lines: Vec<&[u8]> = Vec::with_capacity(11_000);
        let mut tops: HashMap<&[u8], Top> = HashMap::with_capacity(2048);
        for line in RULES.split(|b| *b == b'\n').filter(|l| !l.is_empty()) {
            let name = line.split(|b| *b == b' ').next().unwrap_or_default();
            let at = lines.len();
            let itself = line.len() == name.len();
            let next = at + usize::from(itself);
            let top = tops.entry(name).or_insert(Top {
                itself,
                below: next..next,
            });
            if !itself {
                top.below.end = at + 1;
            }
            lines.push(line);
        }
        Index { lines, tops }
    })
}

const fn unknown(len: usize) -> Info {
    Info { len, typ: None }
}

const fn known(len: usize) -> Info {
    // Nothing here asks whether a suffix is a registry's or a company's.
    Info {
        len,
        typ: Some(Type::Icann),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The library's own way to look at a name, for the comparison.
    fn theirs(host: &str) -> ((usize, usize), bool) {
        let found = psl::List.parse_domain_name(host);
        let len = found
            .as_ref()
            .map_or(host.len(), |d| d.root().unwrap_or_else(|| d.suffix()).len());
        (
            (host.len() - len, host.len()),
            found.map_or_else(|_| !host.contains('.'), |d| d.root().is_none()),
        )
    }

    fn check(host: &str) {
        if host.is_empty() {
            return;
        }
        let ours = (
            Suffixes.get_host_domain(host),
            Suffixes.is_public_suffix(host),
        );
        assert_eq!(ours, theirs(host), "{host}");
    }

    fn rules() -> impl Iterator<Item = String> {
        std::str::from_utf8(RULES).unwrap().lines().map(|line| {
            let parts: Vec<&str> = line.split(' ').rev().collect();
            parts.join(".")
        })
    }

    #[test]
    fn known_names() {
        for (host, own) in [
            ("api.m.example.com", "example.com"),
            ("a.b.co.uk", "b.co.uk"),
            ("co.uk", "co.uk"),
            ("www.ck", "www.ck"),
            ("a.www.ck", "www.ck"),
            ("x.y.other.ck", "y.other.ck"),
            ("someone.github.io", "someone.github.io"),
            ("tv.nothing-like-it", "tv.nothing-like-it"),
            ("localhost", "localhost"),
            ("192.168.1.20", "192.168.1.20"),
            ("example.com.", "example.com."),
        ] {
            let (from, to) = Suffixes.get_host_domain(host);
            assert_eq!(
                (&host[from..to], theirs(host).0),
                (own, (from, to)),
                "{host}"
            );
        }
    }

    /// Every rule itself, with names before it and with its first parts missing or changed.
    #[test]
    fn same_answers_as_the_list_the_library_brings() {
        for rule in rules() {
            let plain = rule.trim_start_matches('!').replacen('*', "any", 1);
            for host in [
                plain.clone(),
                format!("site.{plain}"),
                format!("www.site.{plain}"),
                format!("x{plain}"),
                format!("{plain}x"),
                format!("{plain}."),
                format!("*.{plain}"),
                format!("!www.{plain}"),
                rule.replacen('*', "a-b", 1),
                plain.split_once('.').map_or("", |x| x.1).to_owned(),
                plain.replace('.', "-"),
                plain.to_uppercase(),
            ] {
                check(&host);
            }
        }
    }

    /// Names mixed from the parts of all rules.
    #[test]
    fn same_answers_for_mixed_names() {
        let mut parts: Vec<String> = rules()
            .flat_map(|r| r.split('.').map(str::to_owned).collect::<Vec<_>>())
            .collect();
        parts.sort_unstable();
        parts.dedup();
        let mut seed = 7_u64;
        let mut next = |n: usize| {
            seed ^= seed << 13;
            seed ^= seed >> 7;
            seed ^= seed << 17;
            usize::try_from(seed % n as u64).unwrap()
        };
        let all: Vec<String> = rules().collect();
        for _ in 0..200_000 {
            let mut host = parts[next(parts.len())].clone();
            for _ in 0..next(3) {
                host = format!("{host}.{}", parts[next(parts.len())]);
            }
            if next(2) == 0 {
                host = format!("{host}.{}", all[next(all.len())]);
            }
            check(&host);
        }
    }

    #[test]
    fn odd_input() {
        for host in [
            ".",
            "..",
            "a..b",
            ".com",
            "com.",
            "co.uk.",
            "\n",
            "ac\ncom",
            "a.\n.com",
            "!",
            "*",
            "*.ck",
            "!www.ck",
            "[::1]",
            "ü.de",
            "公司.cn",
        ] {
            check(host);
        }
    }

    /// Writes `suffixes.txt` from the `psl` crate that Cargo.lock names.
    #[test]
    #[ignore = "changes a source file"]
    fn write_the_list() {
        let source = std::env::var("PSL_RULES").expect("PSL_RULES: the psl crate's data/rules.txt");
        let mut rules: Vec<Vec<String>> = std::fs::read_to_string(source)
            .unwrap()
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty())
            .map(|l| {
                let mut p: Vec<String> = l
                    .trim_start_matches('!')
                    .split('.')
                    .rev()
                    .map(str::to_owned)
                    .collect();
                if l.starts_with('!') {
                    let last = p.last_mut().unwrap();
                    *last = format!("!{last}");
                }
                p
            })
            .collect();
        rules.sort_unstable();
        rules.dedup();
        let text: String = rules.iter().map(|p| p.join(" ") + "\n").collect();
        std::fs::write(
            concat!(env!("CARGO_MANIFEST_DIR"), "/src/suffixes.txt"),
            text,
        )
        .unwrap();
    }
}
