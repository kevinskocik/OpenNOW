"""Capture an active OpenNOW 4K Test stream. Run with SERIAL [--seconds 180].

CSV uses device monotonic time. Counts are interval deltas. Empty display fields
indicate missing SurfaceFlinger coverage. Compare totals across many seconds to
allow for frames in flight and delayed MediaCodec render callbacks.
"""
import argparse
import csv
import os
import shlex
import subprocess
import sys
import tempfile
import time

PACKAGE = "com.opencloudgaming.opennow.firetvtest"
STAGES = "assembled incoming accepted queued output decoded submitted rendered".split()
COLOR_FIELDS = (
    "requestedColor", "hdr", "finalizedBitDepth", "finalizedChroma",
    "spsLuma", "spsChroma", "spsChromaIdc", "outputBits", "outputColor",
    "outputProfile", "outputTransfer", "outputStandard",
)


def read_presentations(text):
    times = set()
    for line in text.splitlines():
        fields = line.split()
        if len(fields) == 3 and fields[1].isdigit():
            stamp = int(fields[1])
            if 0 < stamp < 2**63 - 1:
                times.add(stamp)
    return times


def rows(lines, segments):
    previous = None
    for line in lines:
        data = dict(field.split("=", 1) for field in line.split() if "=" in field)
        if "timeNs" not in data or "sessionNs" not in data:
            continue
        older, previous = previous, data
        if not older or older["sessionNs"] != data["sessionNs"]:
            continue
        start, end = int(older["timeNs"]), int(data["timeNs"])
        if end <= start:
            continue
        seconds = (end - start) / 1e9
        row = {"timeNs": end, "seconds": round(seconds, 4)}
        for key, value in data.items():
            if key in ("sessionNs", "timeNs"):
                continue
            if key in COLOR_FIELDS or key in ("lastQueueRestart", "jitterMs", "lossPct", "pingMs", "maxQueueUs", "maxCodecUs", "audioPeakPendingBytes"):
                row[key] = value
            elif key in older:
                row[key] = int(value) - int(older[key])
        for stage in STAGES:
            if stage in row:
                row[stage + "Fps"] = round(row[stage] / seconds, 3)
        for total, stage in (("queueUs", "queued"), ("codecUs", "output"), ("leadUs", "submitted")):
            row["mean" + total[0].upper() + total[1:]] = round(row[total] / row[stage], 1) if row[stage] else ""
        # RTP is the sender's media timeline, not an observation of game rendering.
        pairs = row.get("cadencePairs", 0)
        if pairs > 0:
            for span in ("rtpSpanUs", "arrivalSpanUs"):
                if row.get(span, 0) > 0:
                    row[span[:-6] + "CadenceFps"] = round(pairs * 1e6 / row[span], 3)
            row["meanPositiveArrivalSlipMs"] = round(row["arrivalSlipUs"] / (1000 * pairs), 3)
        row["displayed"] = row["displayedFps"] = ""
        for stamps in segments:
            if min(stamps) <= start and max(stamps) >= end:
                row["displayed"] = sum(start < stamp <= end for stamp in stamps)
                row["displayedFps"] = round(row["displayed"] / seconds, 3)
                break
        yield row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("--seconds", type=int, default=180)
    args = parser.parse_args()
    adb = [os.environ.get("ADB", "adb"), "-s", args.serial]

    def shell(command):
        return subprocess.check_output(adb + ["shell", command], text=True, timeout=8)

    pid = shell("pidof " + PACKAGE).strip()
    if not pid.isdigit():
        raise SystemExit("OpenNOW 4K Test must be running")
    segments = []
    with tempfile.TemporaryFile(mode="w+t") as log:
        capture = subprocess.Popen(adb + ["logcat", "--pid=" + pid, "-v", "raw", "-T", "1",
                                          "-s", "OpenNOWPipeline:I"], stdout=log)
        try:
            until = time.monotonic() + args.seconds
            while time.monotonic() < until:
                layers = shell("dumpsys SurfaceFlinger --list").splitlines()
                for layer in layers:
                    if layer.startswith("SurfaceView - " + PACKAGE + "/"):
                        stamps = read_presentations(shell("dumpsys SurfaceFlinger --latency " + shlex.quote(layer)))
                        if stamps:
                            if not segments or segments[-1].isdisjoint(stamps):
                                segments.append(set())
                            segments[-1].update(stamps)
                time.sleep(1)
        finally:
            capture.terminate()
            capture.wait()
        log.seek(0)
        records = list(rows(log, segments))
    if not records:
        raise SystemExit("No NVST samples. Check the test build and active stream.")
    # An SPS or a decoder output format can first appear after the initial sample.
    writer = csv.DictWriter(sys.stdout, fieldnames=list(dict.fromkeys(k for row in records for k in row)))
    writer.writeheader()
    writer.writerows(records)


if __name__ == "__main__":
    main()
