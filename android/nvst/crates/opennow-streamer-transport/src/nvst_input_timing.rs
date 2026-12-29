//! Aggregate timings only. A DTLS write can carry multiple messages or a
//! different channel, so the next socket write is explicitly a proxy.
use std::time::Instant;

#[derive(Default)]
pub(super) struct InputTiming {
    accepted: u64,
    total_us: u128,
    peak_us: u128,
    pending: Option<Instant>,
    writes: u64,
    write_us: u128,
}

impl InputTiming {
    pub(super) fn accepted(&mut self, event: Instant, now: Instant) {
        let age = now.saturating_duration_since(event).as_micros();
        self.accepted += 1;
        self.total_us += age;
        self.peak_us = self.peak_us.max(age);
        self.pending.get_or_insert(event);
    }

    pub(super) fn transmitted(&mut self, now: Instant) {
        if let Some(first) = self.pending.take() {
            self.writes += 1;
            self.write_us += now.saturating_duration_since(first).as_micros();
        }
    }

    pub(super) fn report(&mut self) {
        if self.accepted == 0 && self.writes == 0 {
            return;
        }
        opennow_streamer_protocol::log::log_async(
            "INFO", "nvst-input",
            &format!("events={} event_to_channel_avg_us={} event_to_channel_max_us={} batches={} first_event_to_next_dtls_avg_us={}",
                self.accepted, self.total_us / u128::from(self.accepted.max(1)), self.peak_us,
                self.writes, self.write_us / u128::from(self.writes.max(1))),
        );
        *self = Self { pending: self.pending, ..Self::default() };
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[test]
    fn timing_tracks_each_event_and_first_event_per_write() {
        let t = Instant::now();
        let mut stats = InputTiming::default();
        stats.accepted(t, t + Duration::from_millis(2));
        stats.accepted(t + Duration::from_millis(2), t + Duration::from_millis(3));
        stats.transmitted(t + Duration::from_millis(4));
        stats.transmitted(t + Duration::from_millis(5));
        assert_eq!((stats.accepted, stats.total_us, stats.peak_us), (2, 3000, 2000));
        assert_eq!((stats.writes, stats.write_us), (1, 4000));
    }
}
