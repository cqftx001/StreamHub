#!/usr/bin/env python3
"""Offline test of check.py's Kafka lag parsing: python3 bench/likes/test_lag.py (no Docker needed)."""
import types
from pathlib import Path

path = Path(__file__).with_name("check.py")
ns = {"__file__": str(path)}
exec(path.read_text().split("video = int(sys.argv[1])")[0], ns)  # definitions only
HEADER = "GROUP TOPIC PARTITION CURRENT-OFFSET LOG-END-OFFSET LAG CONSUMER-ID HOST CLIENT-ID"


def lag(rows, rc=0, raw=None):
    out = raw if raw is not None else "\n".join(
        [HEADER] + [f"streamhub-like-write-behind interaction.like {i} {c} {e} {l} id /h c"
                    for i, (c, e, l) in enumerate(rows)])
    ns["subprocess"] = types.SimpleNamespace(
        run=lambda *a, **k: types.SimpleNamespace(returncode=rc, stdout=out), TimeoutExpired=Exception)
    return ns["consumer_lag"]()


ok = [("1", "1", "0")]
cases = [
    ("all caught up", lag(ok * 6), 0),
    ("lag on one partition", lag([("10", "13", "3")] + ok * 5), 3),
    ("'-' on an empty partition", lag([("-", "0", "-")] * 6), 0),
    ("'-' on a partition with data", lag([("-", "55", "-")] + ok * 5), None),
    ("a partition missing", lag(ok * 5), None),
    ("non-zero exit code", lag(ok * 6, rc=1), None),
    ("unparsable output", lag([], raw="Error: group not found"), None),
]
for name, got, want in cases:
    assert got == want, f"{name}: got {got}, want {want}"
    print(f"ok  {name}: {got}")
