#!/usr/bin/env bash
# 在已安装 80-jobb-memory.conf 的单机上单独启用 JDK 的 native heap trimmer。
set -Eeuo pipefail
umask 077
cd "$(dirname "$0")"
root=/opt/jobb-shortlink
units=/etc/systemd/system
services=(rocketmq-namesrv rocketmq-broker jobb-shortlink)
declare -A intervals=([rocketmq-namesrv]=270000 [rocketmq-broker]=165000 [jobb-shortlink]=135000)
file=85-jobb-native-trim.conf
exec 9>/run/lock/jobb-memory.lock
flock -n 9 || exit 1

healthy() {
    curl -fsS --max-time 3 http://127.0.0.1:8080/actuator/health 2>/dev/null | grep -F '"status":"UP"' >/dev/null
}

java_pid() {
    local pid service=$1
    local -a matches=()
    while read -r pid; do
        if [[ $(readlink -f "/proc/$pid/exe") == "$(readlink -f /opt/jdk/bin/java)" ]]; then
            matches+=("$pid")
        fi
    done < "/sys/fs/cgroup/system.slice/$service.service/cgroup.procs"
    [[ ${#matches[@]} -eq 1 ]] || return 1
    echo "${matches[0]}"
}

check_enabled() {
    local svc pid
    for svc in "${services[@]}"; do
        pid=$(java_pid "$svc")
        nsenter -t "$pid" -m -- /opt/jdk/bin/jcmd -J-Xmx32m -J-XX:+UseSerialGC "$pid" VM.flags -all |
            awk -v expected="${intervals[$svc]}" -v name="$svc" '
              $2=="TrimNativeHeapInterval" && $4==expected { print name, $2, $4; found=1 }
              END { exit !found }'
    done
}

stop_stack() {
    systemctl stop jobb-shortlink
    systemctl stop rocketmq-broker
    systemctl stop rocketmq-namesrv
}

wait_port() {
    local port=$1
    for _ in {1..45}; do
        if ss -H -lnt "sport = :$port" | grep -F ":$port " >/dev/null; then return 0; fi
        sleep 1
    done
    return 1
}

start_stack() {
    systemctl daemon-reload
    systemctl start rocketmq-namesrv
    wait_port 9876
    systemctl start rocketmq-broker
    wait_port 10911
    wait_port 8081
    systemctl start jobb-shortlink
    for _ in {1..60}; do
        if healthy; then
            sleep 3
            healthy
            for unit in "${services[@]}"; do systemctl is-active --quiet "$unit"; done
            return 0
        fi
        sleep 1
    done
    return 1
}

restore() {
    local svc path
    stop_stack
    for svc in "${services[@]}"; do
        path="$units/$svc.service.d/$file"
        if [[ -f "$path" ]]; then mv "$path" "$backup/$svc.disabled"; fi
    done
    start_stack
}

case ${1:-} in
    rollback)
        backup=${2:?Missing backup}
        [[ "$backup" =~ ^/opt/jobb-shortlink/releases/native-trim-[0-9]{8}T[0-9]{6}Z$ && -f "$backup/active" ]]
        (cd "$backup" && sha256sum -c installed.sha256)
        restore
        mv "$backup/active" "$backup/rolled-back"
        exit ;;
    verify) healthy; check_enabled; exit ;;
    check|apply) ;;
    *) echo "Usage: $0 check|apply|verify|rollback BACKUP" >&2; exit 2 ;;
esac

healthy
systemctl is-active --quiet jobb-private-mq
command -v nsenter >/dev/null
[[ -x /opt/jdk/bin/jcmd ]]
for svc in "${services[@]}"; do
    systemctl is-active --quiet "$svc"
    dir="$units/$svc.service.d"
    [[ -s "$dir/80-jobb-memory.conf" && ! -e "$dir/$file" && ! -L "$dir/$file" ]]
    pid=$(java_pid "$svc")
    if grep -az '^JDK_JAVA_OPTIONS=' "/proc/$pid/environ" >/dev/null; then
        echo "Existing JDK_JAVA_OPTIONS for $svc, aborting" >&2
        exit 2
    fi
    echo "$svc ready"
done
JDK_JAVA_OPTIONS=-XX:TrimNativeHeapInterval=135000 /opt/jdk/bin/java -Xmx32m -XX:+UseSerialGC \
    -Xlog:trimnative=info -version 2>&1 | grep -F 'Periodic native trim enabled (interval: 135000 ms)'
echo "Preflight OK"
[[ $1 == apply ]] || exit 0

backup="$root/releases/native-trim-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -m 700 "$backup"
echo "Backup $backup"
cp -p native-trim.sh "$backup/"
paths=()
for svc in "${services[@]}"; do
    cp -p "$units/$svc.service.d/80-jobb-memory.conf" "$backup/$svc.previous"
    printf '[Service]\nEnvironment="JDK_JAVA_OPTIONS=-XX:TrimNativeHeapInterval=%s"\n' \
        "${intervals[$svc]}" > "$backup/$svc.new"
    paths+=("$units/$svc.service.d/$file")
done
on_error() {
    local code=$?
    trap - ERR
    echo "Activation failed, removing new files and restarting previous profile" >&2
    restore
    echo "Previous profile restored" >&2
    exit "$code"
}
trap on_error ERR
for svc in "${services[@]}"; do
    install -m 0644 "$backup/$svc.new" "$units/$svc.service.d/$file"
done
sha256sum "${paths[@]}" > "$backup/installed.sha256"
systemd-analyze verify "${services[@]/%/.service}"
stop_stack
start_stack
check_enabled
healthy
touch "$backup/active"
trap - ERR
echo "Native trim enabled. Backup $backup"
