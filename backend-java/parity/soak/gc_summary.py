"""Summary of a JVM -Xlog:gc log (uptime decorations): pause counts, percentiles, every full GC and every pause over 100 ms.

    python gc_summary.py gc.log [warmup_seconds=120]

Pauses in the first warmup_seconds of uptime (startup and the first requests) are listed apart from steady state.
"""
import json
import re
import sys

LINE = re.compile(r"\[(?P<up>[\d.]+)s\].*GC\(\d+\) Pause (?P<kind>Young|Full|Remark|Cleanup)[^)]*?\((?P<cause>[^)]*)\).*?(?P<before>\d+)M->(?P<after>\d+)M\((?P<cap>\d+)M\) (?P<ms>[\d.]+)ms")


def pct(xs, p):
    if not xs:
        return None
    s = sorted(xs)
    return round(s[min(len(s) - 1, int(p / 100 * len(s)))], 2)


def summary(path, warmup):
    pauses = []
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            m = LINE.search(line)
            if m:
                pauses.append({"up": float(m["up"]), "kind": m["kind"], "cause": m["cause"], "ms": float(m["ms"]),
                               "heap": f'{m["before"]}M->{m["after"]}M({m["cap"]}M)'})
    steady = [p for p in pauses if p["up"] >= warmup]
    out = {"pauses": len(pauses), "warmup_s": warmup}
    for label, ps in (("all", pauses), ("steady", steady)):
        ms = [p["ms"] for p in ps]
        out[label] = {"young": sum(p["kind"] == "Young" for p in ps), "full": sum(p["kind"] == "Full" for p in ps),
                      "p50_ms": pct(ms, 50), "p99_ms": pct(ms, 99), "max_ms": max(ms, default=None),
                      "total_s": round(sum(ms) / 1000, 2), "over_100ms": [p for p in ps if p["ms"] > 100]}
    out["full_gcs"] = [p for p in pauses if p["kind"] == "Full"]
    if pauses:
        span = pauses[-1]["up"] - pauses[0]["up"]
        out["gc_time_share"] = round(sum(p["ms"] for p in pauses) / 1000 / span, 4) if span > 0 else None
    return out


if __name__ == "__main__":
    print(json.dumps(summary(sys.argv[1], float(sys.argv[2]) if len(sys.argv) > 2 else 120.0), indent=1))
