#!/usr/bin/env python3
"""One line from a reduced k6 summary: python3 summary.py <file> <prefix>  (e.g. feed)."""
import json
import sys

m = json.load(open(sys.argv[1]))["metrics"]
p = sys.argv[2]
lat = m[f"{p}_latency"]
count = lambda name: int(m.get(f"{p}_{name}", {}).get("count", 0))
extra = " ".join(f"{k[len(p) + 1:]}={int(v['count'])}" for k, v in sorted(m.items())
                 if k.startswith(p + "_") and "count" in v and k not in (f"{p}_requests",))
print(f"requests={count('requests')} p50={lat['p(50)']:.1f}ms p95={lat['p(95)']:.1f}ms "
      f"p99={lat['p(99)']:.1f}ms max={lat['max']:.0f}ms {extra}")
