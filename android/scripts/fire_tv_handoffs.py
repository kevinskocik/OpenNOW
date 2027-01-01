"""SurfaceFlinger timing for one Fire TV stream, without changing app settings.

Run capture SERIAL trace.pftrace concurrently with the pipeline capture.
Run join LOG SF trace.pftrace > handoffs.csv on the matching logcat -v raw
OpenNOWPipeline log and overlapping dumpsys SurfaceFlinger --latency samples.
The acquire fence signals buffer readiness. LATCH is the compositor event.
Signed deltas allow vendor work to occur before releaseOutputBuffer returns.
"""
import argparse
import csv
import os
from pathlib import Path
import subprocess
import sys
from collections import defaultdict

from fire_tv_presentation import rows

LAYER = b"SurfaceView - com.opencloudgaming.opennow.firetvtest/com.opencloudgaming.opennow.MainActivity#"
QUEUE, ACQUIRE, LATCH, PRESENT = 2, 4, 5, 8


def fields(data):
    """Read uncompressed Perfetto protobuf fields, skipping unrelated payloads."""
    pos = 0

    def varint():
        nonlocal pos
        value = 0
        for shift in range(0, 70, 7):
            if pos == len(data):
                raise ValueError("Truncated Perfetto varint")
            byte = data[pos]
            pos += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value
        raise ValueError("Invalid Perfetto varint")

    while pos < len(data):
        key = varint()
        kind = key & 7
        if kind == 0:
            value = varint()
        else:
            length = varint() if kind == 2 else {1: 8, 5: 4}.get(kind)
            if length is None or length > len(data) - pos:
                raise ValueError("Invalid or truncated Perfetto packet")
            value = data[pos:pos + length]
            pos += length
        yield key >> 3, value


def surface_frames(data):
    # Trace.packet -> TracePacket.graphics_frame_event -> buffer_event.
    frames = defaultdict(lambda: defaultdict(set))
    for tag, packet in fields(data):
        if tag != 1 or LAYER not in packet:
            continue
        event = dict(fields(packet))
        if 57 not in event or event.get(58) != 3:  # CLOCK_MONOTONIC only
            continue
        buffer = dict(fields(event[57])).get(1)
        if not buffer:
            continue
        info = dict(fields(buffer))
        if not info.get(3, b"").startswith(LAYER) or 1 not in info:
            continue
        frames[info[3], info[1], info.get(5)][info[2]].add(event[8])
    by_present = defaultdict(list)
    for (_, number, _), values in frames.items():
        unique = {k: next(iter(v)) for k, v in values.items() if len(v) == 1}
        if PRESENT in unique:
            by_present[unique[PRESENT]].append((number, unique))
    return {stamp: hits[0] for stamp, hits in by_present.items() if len(hits) == 1}


def elapsed(start, end):
    return (end - start) / 1e6 if start and end else ""


def handoffs(log, snapshots, trace):
    samples = list(log)
    calls = defaultdict(list)
    for line in samples:
        if line.startswith("handoffNs="):
            key, *batch = line.split()
            for entry in batch:
                target, callback, start, end = map(int, entry.split(","))
                calls[key.split("=")[1], target].append((callback, start, end))
    frames = surface_frames(trace)
    for session, target, slot, status, actual, ready, error, adjusted, cb_error, _ in rows(samples, snapshots):
        matches = calls[session, target]
        callback, start, end = matches[0] if len(matches) == 1 and status != "ambiguous" else ("", "", "")
        number, events = frames.get(actual, ("", {}))
        queue = events.get(QUEUE, "")
        acquire = events.get(ACQUIRE, "")
        latch = events.get(LATCH, "")
        yield dict(sessionNs=session, targetNs=target, slotNs=slot, status=status,
                   outputNs=callback, releaseStartNs=start, releaseEndNs=end,
                   frameNumber=number, queueNs=queue, acquireFenceNs=acquire,
                   latchNs=latch, readyNs=ready, actualNs=actual, adjustedCallbackNs=adjusted,
                   outputToReleaseMs=elapsed(callback, start), releaseCallMs=elapsed(start, end),
                   releaseEndToQueueMs=elapsed(end, queue), releaseEndToReadyMs=elapsed(end, ready),
                   readyToLatchMs=elapsed(ready, latch), releaseEndToLatchMs=elapsed(end, latch),
                   latchToDisplayMs=elapsed(latch, actual), outputToDisplayMs=elapsed(callback, actual),
                   callbackErrorMs=cb_error, displayErrorMs=error)


def capture(serial, path, seconds):
    if not 1 <= seconds <= 300:
        raise ValueError("Capture duration must be 1 to 300 seconds")
    config = ('buffers { size_kb: 16384 fill_policy: RING_BUFFER } '
              'data_sources { config { name: "android.surfaceflinger.frame" } } '
              'duration_ms: ' + str(seconds * 1000))
    adb = os.environ.get("ADB", "adb")
    with path.open("xb") as output:
        subprocess.run([adb, "-s", serial, "exec-out", "echo '" + config +
                        "' | perfetto --txt -c - -o - 2>/dev/null"],
                       stdout=output, timeout=seconds + 30, check=True)
    if not surface_frames(path.read_bytes()):
        raise ValueError("No OpenNOW SurfaceView presentation events found")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    record = commands.add_parser("capture")
    record.add_argument("serial")
    record.add_argument("trace", type=Path)
    record.add_argument("--seconds", type=int, default=130)
    join = commands.add_parser("join")
    join.add_argument("log", type=argparse.FileType("r"))
    join.add_argument("snapshots", type=argparse.FileType("r"))
    join.add_argument("trace", type=Path)
    args = parser.parse_args()
    if args.command == "capture":
        capture(args.serial, args.trace, args.seconds)
    else:
        writer = None
        for item in handoffs(args.log, args.snapshots, args.trace.read_bytes()):
            if writer is None:
                writer = csv.DictWriter(sys.stdout, fieldnames=item)
                writer.writeheader()
            writer.writerow(item)
        if writer is None:
            parser.error("No slotsNs entries in log")
