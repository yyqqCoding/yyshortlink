set -eu
# Private RocketMQ listeners must never be reachable through the public interface.
for port in 9876 10909 10911 10912 8081 8082; do
 iptables -C INPUT ! -i lo -p tcp --dport "$port" -j DROP 2>/dev/null || iptables -I INPUT ! -i lo -p tcp --dport "$port" -j DROP
 ip6tables -C INPUT ! -i lo -p tcp --dport "$port" -j DROP 2>/dev/null || ip6tables -I INPUT ! -i lo -p tcp --dport "$port" -j DROP
 done
