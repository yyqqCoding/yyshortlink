#!/usr/bin/env bash
# JOBB 单机维护：仅适用于当前 JDK 17 / RocketMQ 5.3.2 及仓库中的 systemd 启动命令。
set -Eeuo pipefail
umask 077
cd "$(dirname "$0")"
root=/opt/jobb-shortlink
mq=/opt/rocketmq
units=/etc/systemd/system
services=(rocketmq-namesrv rocketmq-broker jobb-shortlink)
ns="$mq/config/jobb-namesrv.properties"
proxy="$mq/config/proxy.json"
exec 9>/run/lock/jobb-memory.lock
flock -n 9 || exit 1

health() {
    curl -fs --max-time 3 http://127.0.0.1:8080/actuator/health | grep -F '"status":"UP"' >/dev/null
}

ready() {
    local svc=$1 port=$2
    for _ in {1..45}; do
        if systemctl is-active --quiet "$svc" && ss -H -lnt "sport = :$port" | grep -F ":$port " >/dev/null; then
            echo "$svc port $port ready"
            return 0
        fi
        sleep 1
    done
    return 1
}

stop_stack() {
    systemctl stop jobb-shortlink
    systemctl stop rocketmq-broker
    systemctl stop rocketmq-namesrv
}

start_stack() {
    systemctl daemon-reload
    systemctl start rocketmq-namesrv
    ready rocketmq-namesrv 9876
    systemctl start rocketmq-broker
    ready rocketmq-broker 10911
    ready rocketmq-broker 8081
    systemctl start jobb-shortlink
    for _ in {1..60}; do
        if health; then
            sleep 3
            health
            for svc in "${services[@]}"; do systemctl is-active --quiet "$svc"; done
            echo "Application UP"
            return 0
        fi
        sleep 1
    done
    return 1
}

restore() {
    # 只回退本方案新增的三个 drop-in、NameServer 文件及代理配置。
    local path service
    for service in "${services[@]}"; do
        path="$units/$service.service.d/80-jobb-memory.conf"
        if [[ -f "$path" ]]; then mv "$path" "$backup/$service.disabled"; fi
    done
    if [[ -f "$ns" ]]; then mv "$ns" "$backup/namesrv.disabled"; fi
    cp -p "$backup/proxy.json" "$proxy"
}

if [[ ${1:-} == rollback ]]; then
    backup=${2:?Missing backup directory}
    [[ "$backup" =~ ^/opt/jobb-shortlink/releases/memory-[0-9]{8}T[0-9]{6}Z$ && -f "$backup/active" ]]
    (cd "$backup" && sha256sum -c installed.sha256)
    stop_stack
    restore
    start_stack
    mv "$backup/active" "$backup/rolled-back"
    exit
fi

[[ ${1:-} == apply || ${1:-} == check ]]
[[ -f "$mq/lib/rocketmq-proxy-5.3.2.jar" && ! -e "$ns" && ! -L "$ns" ]]
[[ -f "$proxy" && ! -L "$proxy" ]]
for svc in "${services[@]}"; do
    systemctl is-active --quiet "$svc"
    f="$units/$svc.service.d/80-jobb-memory.conf"
    [[ -s "$svc.conf" && ! -e "$f" && ! -L "$f" ]]
done
health
systemctl is-active --quiet jobb-private-mq
grep -Fxq 'ExecStart=/opt/jdk/bin/java -Xms128m -Xmx384m -jar /opt/jobb-shortlink/app.jar' "$units/jobb-shortlink.service"
grep -Fxq 'ExecStart=/bin/sh /opt/rocketmq/bin/mqnamesrv -n 127.0.0.1:9876' "$units/rocketmq-namesrv.service"
grep -Fq -- '-pc /opt/rocketmq/config/proxy.json' "$units/rocketmq-broker.service"
for svc in rocketmq-namesrv rocketmq-broker; do
    grep -Fxq 'Environment=JAVA_OPT_EXT=-Drocketmq.client.logLevel=WARN' "$units/$svc.service"
done
grep -Fq -- '-Xmx128m' "$mq/bin/runserver.sh"
grep -Fq -- '-Xmx384m' "$mq/bin/runbroker.sh"
[[ -s jobb-namesrv.properties ]]
python3 - "$proxy" <<'PY'
import json, sys
with open(sys.argv[1]) as f:
    cfg=json.load(f)
assert cfg['grpcServerPort']==8081 and cfg['remotingListenPort']==8082
assert cfg.get('grpcServerExecutorThreadPoolNums',4)==4 and cfg.get('grpcThreadPoolNums',4)==4
PY
echo 'Preflight OK'
[[ $1 == apply ]] || exit 0
backup="$root/releases/memory-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -m 700 "$backup"
echo "Backup $backup"
cp -p "$proxy" "$backup/proxy.json"
cp -p apply.sh "$backup/apply.sh"
for svc in "${services[@]}"; do
    cp -p "$units/$svc.service" "$backup/"
done
# 代理只更新已校验的字段，不动其他线上配置。
python3 - "$proxy" "$backup/proxy.new" <<'PY'
import json,sys
with open(sys.argv[1]) as f:
    config=json.load(f)
config.pop('grpcServerExecutorThreadPoolNums',None)
config['grpcThreadPoolNums']=4
with open(sys.argv[2],'x') as out:
    json.dump(config,out,indent=2)
    out.write('\n')
PY
rollback_failure() {
    local code=$?
    trap - ERR
    echo "Activation failed, restoring $backup" >&2
    stop_stack
    restore
    start_stack
    echo "Restored previous configuration" >&2
    exit "$code"
}
trap rollback_failure ERR
stop_stack
install -m 0644 jobb-namesrv.properties "$ns"
cp "$backup/proxy.new" "$proxy"
installed=("$proxy" "$ns")
for svc in "${services[@]}"; do
    path="$units/$svc.service.d/80-jobb-memory.conf"
    if [[ ! -d "$units/$svc.service.d" ]]; then mkdir -m 0755 "$units/$svc.service.d"; fi
    install -m 0644 "$svc.conf" "$path"
    installed+=("$path")
done
sha256sum "${installed[@]}" "$backup/proxy.json" > "$backup/installed.sha256"
systemd-analyze verify "${services[@]/%/.service}"
start_stack
touch "$backup/active"
trap - ERR
echo "Memory profile active. Backup $backup"
