use std::time::{Duration, Instant};

/// One per Fire TV 60 Hz attachment, sampled on the media consumer thread.
/// The first timestamp is userspace receive, not a wire or server timestamp.
#[derive(Default)]
pub(crate) struct Arrival {
    previous: Option<(Instant, Instant)>,
    frames: u64,
    first_gaps: u64,
    assembly_gaps: u64,
    assembly_us: u64,
    handoff_us: u64,
    slow_handoffs: u64,
}

impl Arrival {
    pub(crate) fn observe(&mut self, first: Instant, assembled: Instant, dequeued: Instant) {
        let gap = Duration::from_millis(25);
        if let Some((prior_first, prior_ready)) = self.previous {
            self.first_gaps += u64::from(first.saturating_duration_since(prior_first) > gap);
            self.assembly_gaps += u64::from(assembled.saturating_duration_since(prior_ready) > gap);
        }
        self.previous = Some((first, assembled));
        self.frames += 1;
        self.assembly_us += assembled.saturating_duration_since(first).as_micros() as u64;
        let handoff = dequeued.saturating_duration_since(assembled);
        self.handoff_us += handoff.as_micros() as u64;
        self.slow_handoffs += u64::from(handoff > Duration::from_millis(4));
    }

    pub(crate) fn counters(&self) -> String {
        format!("{},{},{},{},{},{}", self.frames, self.first_gaps, self.assembly_gaps,
            self.assembly_us, self.handoff_us, self.slow_handoffs)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn separates_late_first_packet_assembly_and_handoff() {
        let origin = Instant::now();
        let t = |ms| origin + Duration::from_millis(ms);
        let mut a = Arrival::default();
        a.observe(t(0), t(10), t(11));
        a.observe(t(30), t(32), t(39));
        a.observe(t(45), t(60), t(61));
        assert_eq!(a.counters(), "3,1,1,27000,9000,1");
    }
}
