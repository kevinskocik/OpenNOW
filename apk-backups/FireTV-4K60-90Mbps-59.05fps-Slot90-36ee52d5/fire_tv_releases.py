"""Join raw OpenNOWRelease:I logcat lines to SurfaceFlinger --latency snapshots.

Use the OpenNOW SurfaceView layer and a single session. Pass the two files as
arguments and redirect stdout to CSV. Missing timestamps are not proof of drops.
"""
import argparse
import csv
import sys
from collections import Counter, defaultdict


def correlate(log, snapshots):
    display = defaultdict(set)
    for line in snapshots:
        fields = line.split()
        if len(fields) == 3 and all(f.isdecimal() for f in fields):
            request, actual, ready = map(int, fields)
            if 0 < actual < 2**63 - 1:
                display[request].add((actual, ready))
    releases = []
    for line in log:
        if line.startswith("releaseNs="):
            session, *batch = line.split()
            for entry in batch:
                target, slot, start, end = map(int, entry.split(","))
                releases.append((session.split("=")[1], target, slot, start, end))
    counts = Counter(row[1] for row in releases)
    for session, target, slot, start, end in releases:
        hits = display.get(target, ())
        actual = ready = error = ""
        if counts[target] > 1 or len(hits) > 1:
            status = "ambiguous"
        elif not hits:
            status = "unmatched"
        else:
            status = "matched"
            actual, ready = next(iter(hits))
            if slot:
                error = (actual - slot) / 1e6
        yield (session, target, slot, start, end, status, actual, ready, error)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=argparse.FileType("r"))
    parser.add_argument("snapshots", type=argparse.FileType("r"))
    args = parser.parse_args()
    writer = csv.writer(sys.stdout)
    writer.writerow("sessionNs targetNs expectedVsyncNs schedulingStartNs releaseEndNs status actualNs readyNs errorMs".split())
    writer.writerows(correlate(args.log, args.snapshots))
