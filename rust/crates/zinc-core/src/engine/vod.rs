//! Where a finished video is while this device relays it to a TV.
//!
//! The TV gets an endless stream ([`crate::relay`]), so it knows neither the length nor, after a
//! skip, the place in the video. What the app shows is put together here from three sources: the
//! playlist (length), the relay (where this feed began and how far it got) and the TV (state, and
//! its position in *this* stream, if it reports one). TVs differ in what they report:
//!
//! * most count from the beginning of the stream they were given;
//! * some show the stream's own time stamps, which go on counting after a skip;
//! * the LG webOS TV on the test LAN reports `LG_TRANSITIONING` for as long as it plays a relayed
//!   stream. If it reports no position either, a clock that runs while it plays stands in.

use crate::cast::{MediaRequest, PlaybackState, RemoteStatus};
use crate::relay::FeedMeter;
use std::time::{Duration, Instant};

/// A TV that got data this recently is playing, whatever it calls it.
const ACTIVE_WINDOW: Duration = Duration::from_secs(15);
/// A TV reports the end of the old stream while it switches to the new one.
const SWITCH_GRACE: Duration = Duration::from_secs(8);
/// How far a reported position may be ahead of the clock and still be believed.
const SLACK: Duration = Duration::from_secs(10);
/// Below this, counting from the beginning of the stream or of the video is told apart anew each
/// time; above it, once is enough.
const TELLING: Duration = Duration::from_secs(30);

/// What the TV's position counts from.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Counting {
    FromFeed,
    FromVideo,
}

/// A finished video on its way to the TV.
#[derive(Debug)]
pub(crate) struct Vod {
    /// What was loaded last, to load it again from another place.
    pub media: MediaRequest,
    pub duration: Duration,
    /// Where the last load was asked to begin.
    start: Duration,
    loaded: Instant,
    /// A skip while paused: applied when playback goes on, so that a paused TV stays paused.
    pub pending: Option<Duration>,
    /// Pause was the last thing asked of the TV.
    pub paused: bool,
    counting: Option<Counting>,
    /// Playing time since this feed began, by this device's clock.
    played: Duration,
    /// When the TV was asked last, and whether it was playing.
    seen: Option<(Instant, bool)>,
}

impl Vod {
    pub fn new(media: MediaRequest, duration: Duration, start: Duration, now: Instant) -> Self {
        Self {
            media,
            duration,
            start,
            loaded: now,
            pending: None,
            paused: false,
            counting: None,
            played: Duration::ZERO,
            seen: None,
        }
    }

    /// `to`, but not so close to the end that there is nothing left to play.
    pub fn clamp(&self, to: Duration) -> Duration {
        to.min(self.duration.saturating_sub(Duration::from_secs(1)))
    }

    /// Corrects what the TV reported to what is true for the whole video.
    pub fn correct(&mut self, rs: &mut RemoteStatus, meter: Option<&FeedMeter>, now: Instant) {
        if let Some((at, true)) = self.seen {
            self.played += now.saturating_duration_since(at);
        }
        let began = meter.map_or(self.start, FeedMeter::began);
        let sent = meter.map_or(self.duration, FeedMeter::sent);
        let has_data = meter.is_some_and(|m| m.bytes() > 0);

        let position = self.position(rs.position, began, sent);
        let at_end = position + Duration::from_millis(500) >= self.duration;
        rs.state = match rs.state {
            PlaybackState::Loading if self.paused => PlaybackState::Paused,
            PlaybackState::Loading if at_end && meter.is_some_and(FeedMeter::complete) => {
                PlaybackState::Stopped
            }
            PlaybackState::Loading
                if has_data
                    && (meter.is_some_and(|m| m.active_within(ACTIVE_WINDOW))
                        || sent > position + Duration::from_secs(1)) =>
            {
                PlaybackState::Playing
            }
            PlaybackState::Stopped | PlaybackState::Idle
                if now.saturating_duration_since(self.loaded) < SWITCH_GRACE && !at_end =>
            {
                PlaybackState::Loading
            }
            other => other,
        };
        if matches!(rs.state, PlaybackState::Playing) {
            self.paused = false; // also when playback went on with the TV's own remote
        }
        self.seen = Some((now, rs.state == PlaybackState::Playing));
        rs.position = self.pending.unwrap_or(position);
        rs.duration = Some(self.duration);
    }

    fn position(&mut self, reported: Duration, began: Duration, sent: Duration) -> Duration {
        let by_clock = began + self.played;
        let position = match self.counting(reported, began) {
            Some(Counting::FromFeed) => {
                self.played = reported;
                began + reported
            }
            Some(Counting::FromVideo) => {
                self.played = reported.saturating_sub(began);
                reported
            }
            // Never past what the TV was given: it may be waiting for data.
            None if sent > began => by_clock.min(sent),
            None => by_clock,
        };
        position.min(self.duration)
    }

    fn counting(&mut self, reported: Duration, began: Duration) -> Option<Counting> {
        if reported.is_zero() {
            return None;
        }
        if self.counting.is_some() {
            return self.counting;
        }
        let from_feed = reported <= self.played + SLACK;
        let from_video = reported + SLACK >= began && reported <= began + self.played + SLACK;
        let counting = match (from_feed, from_video) {
            (true, _) => Counting::FromFeed,
            (false, true) => Counting::FromVideo,
            // Neither: the position in the stream before this one, still.
            (false, false) => return None,
        };
        if began >= TELLING {
            self.counting = Some(counting);
        }
        Some(counting)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::ValidatedMediaUrl;

    const fn secs(s: u64) -> Duration {
        Duration::from_secs(s)
    }

    fn vod(start: u64, now: Instant) -> Vod {
        let media = MediaRequest {
            url: ValidatedMediaUrl::parse("http://192.168.1.2:9/media/t/live.ts").unwrap(),
            title: None,
            byte_seekable: false,
            live: true,
            vod: None,
            origin: None,
            subtitle: None,
        };
        Vod::new(media, secs(3600), secs(start), now)
    }

    fn says(state: PlaybackState, position: u64) -> RemoteStatus {
        RemoteStatus {
            state,
            raw_state: String::new(),
            position: secs(position),
            duration: None,
            track_uri: None,
        }
    }

    /// Feeds one report per second and returns the corrected positions in seconds.
    fn run(start: u64, reported: impl Fn(u64) -> RemoteStatus) -> Vec<u64> {
        let t0 = Instant::now();
        let mut v = vod(start, t0);
        (0..6)
            .map(|i| {
                let mut rs = reported(i);
                v.correct(&mut rs, None, t0 + secs(i));
                assert_eq!(rs.duration, Some(secs(3600)));
                rs.position.as_secs()
            })
            .collect()
    }

    #[test]
    fn a_position_in_the_feed_becomes_a_position_in_the_video() {
        let p = run(600, |i| says(PlaybackState::Playing, i));
        assert_eq!(p, vec![600, 601, 602, 603, 604, 605]);
        let p = run(0, |i| says(PlaybackState::Playing, i));
        assert_eq!(p, vec![0, 1, 2, 3, 4, 5]);
    }

    #[test]
    fn a_tv_that_counts_from_the_video_is_not_counted_twice() {
        let p = run(600, |i| says(PlaybackState::Playing, 600 + i));
        assert_eq!(p, vec![600, 601, 602, 603, 604, 605]);
    }

    #[test]
    fn a_tv_without_a_position_gets_a_clock_that_stops_while_paused() {
        let p = run(600, |i| {
            let paused = (2..4).contains(&i);
            says(
                if paused {
                    PlaybackState::Paused
                } else {
                    PlaybackState::Playing
                },
                0,
            )
        });
        assert_eq!(p, vec![600, 601, 602, 602, 602, 603]);
    }

    #[test]
    fn the_position_of_the_stream_before_is_ignored() {
        // Skipped from 2000 to 600; the first answers are still about the old stream.
        let p = run(600, |i| {
            says(PlaybackState::Playing, if i < 2 { 1990 + i } else { i })
        });
        assert_eq!(p, vec![600, 601, 602, 603, 604, 605]);
    }

    #[test]
    fn stopping_while_the_stream_is_switched_is_loading_and_later_it_is_the_end() {
        let t0 = Instant::now();
        let mut v = vod(600, t0);
        let mut rs = says(PlaybackState::Stopped, 0);
        v.correct(&mut rs, None, t0 + secs(2));
        assert_eq!(rs.state, PlaybackState::Loading);
        let mut rs = says(PlaybackState::Stopped, 0);
        v.correct(&mut rs, None, t0 + secs(9));
        assert_eq!(rs.state, PlaybackState::Stopped);
    }

    #[test]
    fn a_skip_while_paused_is_shown_at_once() {
        let t0 = Instant::now();
        let mut v = vod(0, t0);
        v.pending = Some(v.clamp(secs(9999)));
        let mut rs = says(PlaybackState::Paused, 12);
        v.correct(&mut rs, None, t0 + secs(20));
        assert_eq!(rs.position, secs(3599));
        assert_eq!(rs.state, PlaybackState::Paused);
    }
}
