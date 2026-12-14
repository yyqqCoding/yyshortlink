set -eu
export JAVA_HOME=/opt/jdk
export PATH="$JAVA_HOME/bin:$PATH"
cd /opt/rocketmq
mkdir -p /opt/rocketmq/config
cat > /opt/rocketmq/config/broker.conf <<'EOF'
brokerClusterName=JOBB
brokerName=jobb-broker
brokerId=0
brokerIP1=127.0.0.1
namesrvAddr=127.0.0.1:9876
listenPort=10911
autoCreateTopicEnable=true
autoCreateSubscriptionGroup=true
brokerRole=ASYNC_MASTER
flushDiskType=ASYNC_FLUSH
storePathRootDir=/var/lib/rocketmq/store
storePathCommitLog=/var/lib/rocketmq/store/commitlog
mappedFileSizeCommitLog=67108864
fileReservedTime=24
deleteWhen=03
diskMaxUsedSpaceRatio=80
transientStorePoolEnable=false
sendMessageThreadPoolNums=2
pullMessageThreadPoolNums=2
processReplyMessageThreadPoolNums=2
queryMessageThreadPoolNums=2
clientManageThreadPoolNums=2
heartbeatThreadPoolNums=2
loadBalanceProcessorThreadPoolNums=2
endTransactionThreadPoolNums=2
consumerManageThreadPoolNums=2
adminBrokerThreadPoolNums=2
serverSelectorThreads=1
serverWorkerThreads=2
serverCallbackExecutorThreads=2
EOF
cat > /opt/rocketmq/config/proxy.json <<'EOF'
{"grpcServerPort":8081,"remotingListenPort":8082,"grpcBossLoopNum":1,"grpcWorkerLoopNum":2,"grpcServerExecutorThreadPoolNums":4,"grpcClientEventLoopThreads":2,"grpcClientExecutorThreadPoolNums":2,"remotingClientWorkerThreads":2,"remotingClientCallbackExecutorThreads":2,"namesrvAddr":"127.0.0.1:9876"}
EOF
# Replace release JVM defaults for this small server, keeping executable upstream launchers.
sed -i -E 's/-Xms[0-9]+[gGmM]/-Xms64m/g; s/-Xmx[0-9]+[gGmM]/-Xmx128m/g; s/-Xmn[0-9]+[gGmM]//g' bin/runserver.sh
sed -i -E 's/-Xms[0-9]+[gGmM]/-Xms128m/g; s/-Xmx[0-9]+[gGmM]/-Xmx384m/g; s/-Xmn[0-9]+[gGmM]//g; s/-XX:MaxDirectMemorySize=[0-9]+[gGmM]//g; s/-XX:\+AlwaysPreTouch//g' bin/runbroker.sh
cat > /etc/systemd/system/rocketmq-namesrv.service <<'EOF'
[Unit]
Description=RocketMQ NameServer
After=network.target
[Service]
WorkingDirectory=/opt/rocketmq
Environment=JAVA_HOME=/opt/jdk
Environment=PATH=/opt/jdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
Environment=JAVA_OPT_EXT=-Drocketmq.client.logLevel=WARN
ExecStart=/bin/sh /opt/rocketmq/bin/mqnamesrv -n 127.0.0.1:9876
Restart=on-failure
RestartSec=10
[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/rocketmq-broker.service <<'EOF'
[Unit]
Description=RocketMQ Broker and Local Proxy
After=network.target rocketmq-namesrv.service
Requires=rocketmq-namesrv.service
[Service]
WorkingDirectory=/opt/rocketmq
Environment=JAVA_HOME=/opt/jdk
Environment=PATH=/opt/jdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
Environment=JAVA_OPT_EXT=-Drocketmq.client.logLevel=WARN
ExecStart=/bin/sh /opt/rocketmq/bin/mqbroker -c /opt/rocketmq/config/broker.conf --enable-proxy -pc /opt/rocketmq/config/proxy.json
Restart=on-failure
RestartSec=15
TimeoutStopSec=30
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --now rocketmq-namesrv rocketmq-broker

