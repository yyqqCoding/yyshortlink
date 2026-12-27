#!/usr/bin/env bash
# 在 Linux 主机上只读采样，不触发 GC，不访问业务数据。
set -euo pipefail
date -Is
python3 - "${1:-12}" <<'PY'
import sys
import time
from pathlib import Path

seconds = int(sys.argv[1])
if not 1 <= seconds <= 3600:
    raise SystemExit("采样秒数应在 1 到 3600 之间")

def snapshot():
    keys = {"pswpin", "pswpout", "workingset_refault_file", "pgmajfault",
            "pgscan_direct", "pgscan_kswapd"}
    values = {}
    for line in Path("/proc/vmstat").read_text().splitlines():
        key, value = line.split()
        if key in keys:
            values[key] = int(value)
    available = next(int(line.split()[1]) / 1024 for line in
                     Path("/proc/meminfo").read_text().splitlines() if line.startswith("MemAvailable:"))
    cpu = list(map(int, Path("/proc/stat").read_text().splitlines()[0].split()[1:9]))
    values.update(time=sum(cpu), idle=cpu[3], iowait=cpu[4])
    full = Path("/proc/pressure/memory").read_text().splitlines()[1]
    values["full_us"] = int(full.split("total=")[-1])
    return available, values

memory, first = snapshot()
samples = [memory]
for _ in range(seconds):
    time.sleep(1)
    memory, last = snapshot()
    samples.append(memory)
print("MemAvailable min/mean/max MiB:", *[round(v, 1) for v in
      (min(samples), sum(samples) / len(samples), max(samples))])
print("Delta", seconds, "s:", {key: last[key] - value for key, value in first.items()})

services = {"jobb-shortlink.service", "rocketmq-namesrv.service", "rocketmq-broker.service"}
for proc in Path("/proc").glob("[0-9]*"):
    try:
        service = (proc / "cgroup").read_text().strip().split("/")[-1]
        if service not in services or (proc / "comm").read_text().strip() != "java":
            continue
        print(service, "PID", proc.name)
        for name in ("smaps_rollup", "status"):
            for line in (proc / name).read_text().splitlines():
                if line.startswith(("Pss:", "Pss_Anon:", "Pss_File:", "SwapPss:", "VmRSS:", "Threads:")):
                    print(line)
    except (FileNotFoundError, ProcessLookupError):
        continue
PY
