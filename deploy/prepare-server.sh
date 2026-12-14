set -eu
cd /opt/jobb-shortlink
mkdir -p releases caddy web /var/lib/jobb-shortlink/exports
if [ ! -f /swapfile ]; then fallocate -l 2G /swapfile; chmod 600 /swapfile; mkswap /swapfile >/dev/null; swapon /swapfile; grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab; fi
mkdir -p /opt/rocketmq
if [ ! -f /opt/rocketmq/bin/mqbroker ]; then
 curl -fsSL --retry 2 https://archive.apache.org/dist/rocketmq/5.3.2/rocketmq-all-5.3.2-bin-release.zip -o /tmp/rocketmq.zip
 mkdir -p /tmp/mq-unpack
 cd /tmp/mq-unpack
 /opt/jdk/bin/jar xf /tmp/rocketmq.zip
 cp -a rocketmq-all-5.3.2-bin-release/. /opt/rocketmq/
fi
