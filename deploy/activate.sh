set -eu
cd /opt/jobb-shortlink
systemctl stop jobb-shortlink
cp app.jar releases/app-previous.jar
python3 /tmp/rotate-secrets.py
cp releases/runtime-compose.yml runtime-compose.yml
docker compose -p jobb-shortlink -f runtime-compose.yml up -d
cp releases/jobb-shortlink.service /etc/systemd/system/jobb-shortlink.service
sed -i 's/\r$//' /etc/systemd/system/jobb-shortlink.service
systemctl daemon-reload
cp releases/app-new.jar app.jar
systemctl start jobb-shortlink
