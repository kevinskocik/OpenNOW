"""Join raw OpenNOWPipeline logcat with SurfaceView --latency snapshots.

Use one playback session with overlapping snapshots. Unmatched requests can
also indicate missing coverage. Callback timestamps already include the
device-specific report correction. Use actualNs for displayed cadence.
"""
import argparse
import csv
import sys
from collections import defaultdict

from fire_tv_releases import correlate


def rows(log, snapshots):
    releases = []
    callbacks = defaultdict(list)
    for line in log:
        if not line.startswith(("slotsNs=", "callbacksNs=")):
            continue
        head, *pairs = line.split()
        session = head.split("=")[1]
        if head.startswith("slotsNs="):
            # Adapt the compact report to the existing ambiguity-aware join.
            releases.append("releaseNs=" + session + "".join(" " + pair + ",0,0" for pair in pairs))
        else:
            for pair in pairs:
                target, corrected = map(int, pair.split(","))
                callbacks[session, target].append(corrected)
    for session, target, slot, _, _, status, actual, ready, error in correlate(releases, snapshots):
        stamps = callbacks[session, target]
        stamp = stamps[0] if len(stamps) == 1 and status != "ambiguous" else ""
        yield (session, target, slot, status, actual, ready, error if slot else "", stamp,
               (stamp - slot) / 1e6 if stamp and slot else "",
               (stamp - actual) / 1e6 if stamp and actual else "")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=argparse.FileType("r"))
    parser.add_argument("snapshots", type=argparse.FileType("r"))
    args = parser.parse_args()
    writer = csv.writer(sys.stdout)
    writer.writerow(("sessionNs targetNs expectedVsyncNs status actualNs readyNs displayErrorMs "
                     "adjustedCallbackNs callbackErrorMs callbackMinusDisplayMs").split())
    writer.writerows(rows(args.log, args.snapshots))
