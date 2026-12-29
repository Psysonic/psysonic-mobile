use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;

use super::source::{OnDemand, OD_SEEK_GAP};
use crate::stream::cushion::{LoadView, Loaded};

/// What of a ranged song is there, for the cushion.
pub(crate) struct RangedView {
    pub(crate) read_to: Arc<AtomicU64>,
    pub(crate) downloaded_to: Arc<AtomicUsize>,
    pub(crate) tail_ready: Arc<AtomicBool>,
    pub(crate) tail_filled_from: Arc<AtomicU64>,
    pub(crate) total_size: u64,
    pub(crate) done: Arc<AtomicBool>,
    pub(crate) on_demand: Arc<OnDemand>,
}

impl RangedView {
    /// The end of the bytes that follow `from` without a hole.
    fn covered_to(&self, from: u64) -> u64 {
        let linear = self.downloaded_to.load(Ordering::Relaxed) as u64;
        let mut end = from;
        loop {
            let mut next = self.on_demand.coverage_end(end).unwrap_or(end);
            if end < linear {
                next = next.max(linear);
            }
            if self.tail_ready.load(Ordering::Relaxed)
                && end >= self.tail_filled_from.load(Ordering::Relaxed)
            {
                next = self.total_size;
            }
            if next <= end {
                return end;
            }
            end = next;
        }
    }
}

impl LoadView for RangedView {
    fn loaded(&self) -> Loaded {
        let read_to = self.read_to.load(Ordering::Relaxed);
        Loaded {
            read_to,
            covered_to: self.covered_to(read_to),
            received: self.downloaded_to.load(Ordering::Relaxed) as u64 + self.on_demand.received(),
            total: Some(self.total_size),
            finished: self.done.load(Ordering::SeqCst),
        }
    }

    /// After a jump ahead the download is still busy with the part before it: on a slow line it
    /// must not take the bandwidth from what plays next.
    fn keep_loading(&self) {
        let read_to = self.read_to.load(Ordering::Relaxed);
        let linear = self.downloaded_to.load(Ordering::Relaxed) as u64;
        if read_to <= linear.saturating_add(OD_SEEK_GAP) {
            return;
        }
        let covered = self.covered_to(read_to);
        if covered < self.total_size {
            self.on_demand.keep_ahead(covered);
        }
    }
}
