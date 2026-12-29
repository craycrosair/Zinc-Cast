//! Where a site's own name starts, for the ad blocker: `shop.example.co.uk` belongs to `example.co.uk`.
//!
//! The ad-block library can bring its own copy of the public suffix list, but as 860 KB of machine
//! code. This is the same list as text (150 KB, 45 KB in the app file), searched where it lies:
//! nothing is unpacked or read at start. The rules around it (`addr`) are the ones the library uses.
//!
//! `suffixes.txt` holds one rule per line, from Mozilla's Public Suffix List (MPL-2.0) as the `psl`
//! crate has it, with the parts turned round and sorted part by part: `*.ck` is `ck.*`, `!www.ck` is
//! `ck.!www`. A test compares every rule with that crate; on a new version of it, run
//! `PSL_RULES=<its data/rules.txt> cargo test -p zinc-core suffixes -- --ignored` to write the file again.

use adblock::url_parser::{set_domain_resolver, ResolvesDomain};
use addr::parser::DomainName;
use psl_types::{Info, List, Type};
use std::cmp::Ordering;
use std::sync::Once;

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
    fn find<'a, T>(&self, labels: T) -> Info
    where
        T: Iterator<Item = &'a [u8]>,
    {
        let mut info = Info { len: 0, typ: None };
        // The rule parts matched so far with a dot behind each, and the lines that start with them.
        let mut path: Vec<u8> = Vec::with_capacity(64);
        let mut lines = RULES;
        let mut len = 0;
        for label in labels {
            let start = path.len();
            len += label.len() + usize::from(start > 0);
            if start == 0 {
                info.len = len; // a last part that isn't on the list counts by itself
            }
            // Exceptions and "any name" sort before every other name.
            let mut any = false;
            for line in lines.split(|b| *b == b'\n') {
                match line.get(start) {
                    Some(b'!') if &line[start + 1..] == label => {
                        return known(len - label.len() - 1);
                    }
                    Some(b'!') => {}
                    first => {
                        any = first == Some(&b'*');
                        break;
                    }
                }
            }
            path.extend_from_slice(label);
            lines = &lines[position(lines, &path, None)..];
            let here = lines.split(|b| *b == b'\n').next().unwrap_or_default();
            if here == path && !here.is_empty() && !label.starts_with(b"!") {
                info = known(len);
                any = false;
                lines = &lines[(here.len() + 1).min(lines.len())..];
            }
            // What sorts after "path.anything": the path followed by the lowest byte above a dot.
            lines = &lines[..position(lines, &path, Some(1))];
            if lines.is_empty() {
                if any {
                    info = known(len);
                }
                break;
            }
            // As in the crate, a name with rules of its own isn't "any name": *.run.app doesn't
            // cover mtls.run.app, because there is a *.mtls.run.app.
            path.push(b'.');
        }
        info
    }
}

const fn known(len: usize) -> Info {
    // Nothing here asks whether a suffix is a registry's or a company's.
    Info {
        len,
        typ: Some(Type::Icann),
    }
}

/// Where in `lines` (whole, sorted lines) the first one stands that isn't below `key` and `last`.
fn position(lines: &[u8], key: &[u8], last: Option<u8>) -> usize {
    let (mut low, mut high) = (0, lines.len());
    while low < high {
        let middle = low + (high - low) / 2;
        let start = lines[low..middle]
            .iter()
            .rposition(|b| *b == b'\n')
            .map_or(low, |i| low + i + 1);
        let end = lines[start..high]
            .iter()
            .position(|b| *b == b'\n')
            .map_or(high, |i| start + i);
        if order(&lines[start..end], key, last) == Ordering::Less {
            low = (end + 1).min(high);
        } else {
            high = start;
        }
    }
    low
}

/// Compares part by part: a dot sorts below every other byte.
fn order(line: &[u8], key: &[u8], last: Option<u8>) -> Ordering {
    let rank = |b: &u8| if *b == b'.' { 0 } else { *b };
    line.iter().map(rank).cmp(key.iter().map(rank).chain(last))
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
            let parts: Vec<&str> = line.split('.').rev().collect();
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
        let text: String = rules.iter().map(|p| p.join(".") + "\n").collect();
        std::fs::write(
            concat!(env!("CARGO_MANIFEST_DIR"), "/src/suffixes.txt"),
            text,
        )
        .unwrap();
    }
}
