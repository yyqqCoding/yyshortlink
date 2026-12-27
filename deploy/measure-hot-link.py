"""在 JOBB 服务器测一次同一访客并发。固定本机、专用分组和流量上限。"""

import collections
import concurrent.futures
import datetime
import hashlib
import http.client
import json
import math
import os
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import threading
import time
import uuid


ROOT = Path("/opt/jobb-shortlink")
HOST = "jobb.lol"
TARGET = "https://example.com/jobb-load-check"
GROUP = "热点压测-20261227-170737"
CONTEXT = ssl.create_default_context()
PROFILES = (
    ("Windows Chrome/120", "Chrome", "Windows", "Desktop", "search.example"),
    ("iPhone Mobile Safari/17", "Safari", "iOS", "Mobile", "social.example"),
    ("Windows Edg/120", "Edge", "Windows", "Desktop", "email.example"),
    ("Linux Firefox/121", "Firefox", "Linux", "Desktop", "ref.example"),
    ("Android OPR/78", "Opera", "Android", "Mobile", "ads.example"),
)


class Stop(Exception):
    pass


def require(ok, reason):
    if not ok:
        raise Stop(reason)


def profile(i):
    return PROFILES[int("00000000001111222334"[(i - 1) % 20])]


class LocalHTTPS(http.client.HTTPSConnection):
    def __init__(self):
        super().__init__(HOST, timeout=5, context=CONTEXT)

    def connect(self):
        raw = socket.create_connection(("127.0.0.1", 443), timeout=self.timeout)
        self.sock = CONTEXT.wrap_socket(raw, server_hostname=HOST)

    def fetch(self, method, path, headers=None, data=None):
        self.request(method, path, body=data, headers=headers or {})
        response = self.getresponse()
        return response.status, response.headers, response.read()


def health():
    client = LocalHTTPS()
    try:
        status, _, body = client.fetch("GET", "/actuator/health")
        require(status == 200 and json.loads(body)["status"] == "UP", "健康检查失败")
    finally:
        client.close()


class Admin(LocalHTTPS):
    def __init__(self):
        super().__init__()
        self.cookies = {}
        self.csrf = None

    def api(self, path, method="GET", body=None, expected=200):
        headers = {"Content-Type": "application/json",
                   "Cookie": "; ".join(k + "=" + v for k, v in self.cookies.items())}
        if method != "GET":
            headers[self.csrf["headerName"]] = self.csrf["token"]
        payload = json.dumps(body).encode() if body is not None else None
        code, response, data = self.fetch(method, "/api/" + path, headers, payload)
        for cookie in response.get_all("Set-Cookie", []):
            k, v = cookie.split(";", 1)[0].split("=", 1)
            self.cookies[k] = v
        require(code == expected, f"管理接口 {method} {path.split('/')[0]} 返回 {code}")
        if data and expected != 401:
            return json.loads(data)["data"]

    def login(self):
        self.csrf = self.api("auth/csrf")
        lines = (ROOT / "admin-login.txt").read_text().splitlines()
        credential = dict(line.split(" ", 1) for line in lines)
        self.api("auth/login", "POST", {"username": credential["Username"], "password": credential["Password"]})

    def logout(self):
        self.api("auth/logout", "POST", {}, 204)
        self.api("auth/me", expected=401)
        print("已退出并验证 401")


def redis_read(command, key):
    require(command in ("GET", "PTTL") and key.startswith("shortlink:") and
            all(c.isascii() and (c.isalnum() or c == ":") for c in key), "无效计数键")
    with socket.create_connection(("127.0.0.1", 6379), timeout=2) as conn:
        conn.sendall((command + " " + key + "\r\n").encode())
        with conn.makefile("rb") as f:
            line = f.readline().strip()
            if line == b"$-1":
                return 0
            if line.startswith(b":"):
                return int(line[1:])
            require(line.startswith(b"$"), "Redis 只读检查失败")
            return int(f.readline())


def quota():
    key = hashlib.sha256(b"127.0.0.1").hexdigest()
    return redis_read("GET", "shortlink:ratelimit:redirect:" + key)


class Guard:
    def __init__(self):
        self.start = int(time.time())
        self.samples = []

    def sample(self):
        mem = next(s for s in Path("/proc/meminfo").read_text().splitlines() if s.startswith("MemAvailable:"))
        vm = dict(s.split() for s in Path("/proc/vmstat").read_text().splitlines())
        item = (int(mem.split()[1]) / 1024, int(vm["pswpin"]), int(vm["pswpout"]))
        self.samples.append(item)
        require(item[0] >= 100, "可用内存低于 100 MiB")
        return item

    def continuous(self, start):
        return len(self.samples) >= 5 and all(sum(a[start:]) < sum(b[start:])
                for a, b in zip(self.samples[-5:-1], self.samples[-4:]))

    def check(self, full=True):
        sample = self.sample()
        if self.continuous(1):
            require(not self.continuous(2), "持续换出")
            print("换页暂停 10 秒")
            for _ in range(10):
                time.sleep(1)
                self.sample()
            require(not self.continuous(1) and self.samples[-1][2] == sample[2], "换页未恢复")
            full = True
        if not full:
            return
        health()
        pattern = "Access publishing sent=.*(failed|dropped)=[1-9]|Analytics consumption paused|Analytics processed=.*rejected=[1-9]"
        result = subprocess.run(["journalctl", "-q", "-u", "jobb-shortlink", "--since", "@" + str(self.start),
                                 "--no-pager", "--grep=" + pattern], capture_output=True, timeout=5)
        require(result.returncode in (0, 1) and not result.stdout.strip() and not result.stderr.strip(), "消息日志异常")


def one(client, route, number, token, latch):
    p = profile(number)
    headers = {"Cookie": "__Host-jobb_visitor=" + token, "Referer": "https://" + p[4] + "/",
               "User-Agent": p[0] + " JOBBProbe/" + format(number, "03d")}
    latch.wait(timeout=5)
    start = time.monotonic_ns()
    fresh = client.sock is None
    if fresh:
        client.connect()
    ready = time.monotonic_ns()
    sent = time.time_ns() / 1e6
    status, response, _ = client.fetch("GET", route, headers)
    received = time.time_ns() / 1e6
    total = (time.monotonic_ns() - start) / 1e6
    require(status == 302 and response.get("Location") == TARGET and "no-store" in response.get("Cache-Control", "")
            and not response.get("Set-Cookie"), f"序号 {number} 响应异常，状态 {status}")
    return fresh, (ready - start) / 1e6, sent, received, total


def quantiles(values):
    ordered = sorted(values)
    return [round(ordered[math.ceil(len(ordered) * p) - 1], 2) for p in (.5, .95, .99, 1)] if ordered else []


def report(admin, scope, n, end=None):
    if end is not None:
        initial = None
        while True:
            pv = admin.api("analytics/overview?" + scope)["pv"]
            if initial is None:
                initial = pv
            if pv >= n:
                break
            require(time.monotonic() - end < 60, "统计 60 秒未追平")
            time.sleep(.3)
        print("首查 PV", initial, "追平观察 ms", round((time.monotonic() - end) * 1000))
    data = admin.api("analytics/report?" + scope)
    v = data["visitors"]
    expected = 12 if n else 0
    require(data["overview"]["pv"] == n and data["overview"]["uv"] == expected and
            v["newUv"] == v["totalUv"] == expected and v["returningUv"] == 0 and
            sum(r["pv"] for r in data["trend"]) == n, "报表总览或趋势不符")
    for k, label in enumerate(("BROWSER", "OS", "DEVICE", "SOURCE"), 1):
        d = data["distributions"][label]
        require(not d["truncated"] and {r["value"]: r["pv"] for r in d["items"]} ==
                collections.Counter(profile(i)[k] for i in range(1, n + 1)), "报表维度不符")
    print("报表核对 PV / UV", n, expected)


def audit(link_id, tokens, readings):
    # 仅从本次新建短链读取合成请求。进程间以管道传递，不将访客标识或时间明细写入文件。
    sql = f"""
        set time_zone='+00:00';
        select right(a.user_agent,3),hex(a.visitor_id),hex(a.ingest_batch_id),hex(v.first_batch_id),
               unix_timestamp(a.access_time)*1000,unix_timestamp(a.created_at)*1000
        from link_access_log a left join link_visitor_daily v
          on v.link_id=a.link_id and v.stat_date=a.stat_date and v.visitor_id=a.visitor_id
        where a.link_id={int(link_id)} and a.user_agent like '% JOBBProbe/___' limit 241;
    """
    proc = subprocess.run(["docker", "exec", "-i", "jobb-shortlink-mysql-1", "sh", "-c",
                           'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" "$MYSQL_DATABASE" -N -B'],
                          input=sql, text=True, timeout=10, capture_output=True, check=True)
    rows = proc.stdout.splitlines()
    require(len(rows) == len(readings) == 240, "入库明细数不符")
    seen = set()
    batches = collections.defaultdict(collections.Counter)
    first = {}
    segments = collections.defaultdict(list)
    for line in rows:
        seq, visitor, batch, first_batch, at, inserted = line.split("\t")
        i = int(seq)
        require(1 <= i <= 240 and i not in seen, "序号重复或越界")
        seen.add(i)
        person = ((i - 1) // 10) % 12
        require(visitor == tokens[person].replace("-", "").upper(), "访客映射不符")
        batches[person][batch] += 1
        require(first.setdefault(person, first_batch) == first_batch, "同一访客对应多个首次批号")
        fresh, setup, sent, received, total = readings[i - 1]
        at = float(at)
        require(sent - 1.1 <= at <= received + 1, "事件与请求时间未对齐")
        segments["建连请求总耗时" if fresh else "复用请求总耗时"].append(total)
        if fresh:
            segments["TCP 和 TLS 建连"].append(setup)
        segments["连接就绪至事件"].append(at - sent)
        segments["事件至响应读完"].append(received - at)
        segments["事件至 SQL 插入"].append(float(inserted) - at)
    require(len(first) == 12 and all(first[p] in b and sum(b.values()) == 20 for p, b in batches.items()),
            "首次批号或访问次数不符")
    print("每人 20 次，出现同批重复访客数", sum(max(b.values()) > 1 for b in batches.values()),
          "跨批访客数", sum(len(b) > 1 for b in batches.values()))
    for name, values in segments.items():
        print(name, len(values), "P50 P95 P99 max ms", quantiles(values))


def measure(admin, guard, item, route):
    scope = "scopeType=LINK&range=TODAY&scopeId=" + str(item["id"])
    tokens = [str(uuid.uuid4()) for _ in range(12)]
    clients = [LocalHTTPS() for _ in range(10)]
    readings = []
    started = time.monotonic()
    try:
        status, h, _ = clients[0].fetch("HEAD", route)
        require(status == 302 and h.get("Location") == TARGET and not h.get("Set-Cookie"), "HEAD 验证失败")
        report(admin, scope, 0)
        key = "shortlink:redirect:" + item["shortCode"]
        with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
            for wave in range(24):
                if wave:
                    time.sleep(max(0, tick + 3 - time.monotonic()))
                guard.check(wave % 4 == 0)
                require(quota() + 10 <= 290, "限流余量不足")
                require(time.monotonic() - started < 360, "运行超时")
                ttl = redis_read("PTTL", key)
                latch = threading.Barrier(10)
                tick = time.monotonic()
                tasks = [pool.submit(one, clients[j], route, wave * 10 + j + 1, tokens[wave % 12], latch)
                         for j in range(10)]
                readings.extend(task.result() for task in tasks)
                end = time.monotonic()
                if ttl <= 0 or wave == 0:
                    print("波次", wave + 1, "前后 TTL ms", ttl, redis_read("PTTL", key),
                          "响应 ms", quantiles([r[-1] for r in readings[-10:]]))
                if wave in (11, 23):
                    report(admin, scope, len(readings), end)
                    guard.check()
        print("GET", len(readings), "耗时秒", round(end - started, 2),
              "响应 P50 P95 P99 max ms", quantiles([r[-1] for r in readings]))
        time.sleep(5)
        report(admin, scope, 240)
        audit(item["id"], tokens, readings)
    finally:
        for client in clients:
            client.close()


def run():
    guard = Guard()
    guard.check()
    require(guard.samples[0][0] > 250 and quota() == 0, "内存或限流预检未通过")
    require(time.strftime("%H%M") < "2345", "避开业务跨日窗口")
    admin = Admin()
    try:
        admin.login()
        try:
            groups = [g for g in admin.api("groups") if g["name"] == GROUP]
            require(len(groups) == 1, "缺少专用分组")
            gid = groups[0]["id"]
            summary = "analytics/overview?scopeType=GROUP&range=TODAY&scopeId=" + str(gid)
            before = admin.api(summary)
            expires = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(minutes=15)
            name = "同访客并发-" + time.strftime("%Y%m%d-%H%M%S")
            print("测试批次", name, "起测可用 MiB", round(guard.samples[0][0], 1))
            require(guard.sample()[0] > 250 and quota() == 0, "创建前资源复核失败")
            item = admin.api("links", "POST", {
                "name": name, "groupId": gid, "targetUrl": TARGET, "expireAt": expires.isoformat()
            }, 201)
            route = "/" + item["shortCode"]
            try:
                require(str(item["groupId"]) == str(gid), "分组不符")
                measure(admin, guard, item, route)
                after = admin.api(summary)
                require(after["pv"] - before["pv"] == 240 and after["uv"] - before["uv"] == 12, "分组增量不符")
                print("分组累计 PV / UV", after["pv"], after["uv"])
            finally:
                admin.api("links/" + str(item["id"]), "DELETE", expected=204)
                verify = LocalHTTPS()
                try:
                    require(verify.fetch("HEAD", route)[0] == 404, "清理后未返回 404")
                    print("已软删除，HEAD 404")
                finally:
                    verify.close()
        finally:
            admin.logout()
    finally:
        admin.close()
        samples = guard.samples
        print("最低采样可用 MiB", round(min(r[0] for r in samples), 1), "换入/换出页",
              samples[-1][1] - samples[0][1], samples[-1][2] - samples[0][2])
        health()
    print("健康 UP")


if __name__ == "__main__":
    if sys.argv[1:] != ["--run-once"] or not ROOT.is_dir() or os.name != "posix":
        sys.exit("仅在 JOBB 服务器明确执行 --run-once，操作会产生真实统计。")
    import fcntl
    try:
        with open("/run/lock/jobb-hot-link.lock", "a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            run()
    except Stop as failure:
        sys.exit(str(failure))
    except Exception as failure:
        sys.exit("核验中止，请核对测试分组及服务日志。异常类型 " + type(failure).__name__)
