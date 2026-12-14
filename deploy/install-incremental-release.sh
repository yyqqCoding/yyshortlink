#!/usr/bin/env bash
set -Eeuo pipefail

ROOT=/opt/jobb-shortlink
RELEASE_ID=${1:-}
[[ "$RELEASE_ID" =~ ^[0-9]{8}T[0-9]{6}Z$ ]] || {
  echo "Invalid release identifier" >&2
  exit 2
}
STAGE="$ROOT/releases/incoming-$RELEASE_ID"
if [[ -d "$STAGE/$RELEASE_ID" ]]; then
  STAGE="$STAGE/$RELEASE_ID"
fi
BACKUP="$ROOT/releases/audit-backup-$RELEASE_ID-$(date -u +%H%M%S)"
APP="$ROOT/app.jar"
WEB="$ROOT/web"

for required in "$STAGE/SHA256SUMS" "$STAGE/app.jar" \
  "$STAGE/web/index.html" "$STAGE/web/app.js" "$STAGE/web/style.css" "$APP"; do
  [[ -f "$required" ]] || { echo "Missing required release file: $required" >&2; exit 2; }
done
(
  cd "$STAGE"
  sha256sum --check --strict SHA256SUMS
)
[[ -d "$WEB" ]] || { echo "Web root is missing: $WEB" >&2; exit 2; }
systemctl is-active --quiet jobb-shortlink || {
  echo "JOBB Shortlink is not active before deployment" >&2
  exit 2
}
[[ ! -e "$BACKUP" ]] || { echo "Backup already exists: $BACKUP" >&2; exit 2; }
manifest=$(unzip -p "$STAGE/app.jar" META-INF/MANIFEST.MF | tr -d '\r')
grep -Fx 'Main-Class: org.springframework.boot.loader.launch.JarLauncher' <<<"$manifest" >/dev/null || {
  echo "Release JAR is not a Spring Boot executable archive" >&2
  exit 2
}
archive_entries=$(unzip -Z1 "$STAGE/app.jar")
if ! grep -Fx 'BOOT-INF/classes/lol/jobb/shortlink/ShortLinkApplication.class' <<<"$archive_entries" >/dev/null; then
  echo "Release JAR is missing the application entry point" >&2
  exit 2
fi

mkdir -p "$BACKUP/web"
cp -a "$APP" "$BACKUP/app.jar"
cp -a "$WEB/." "$BACKUP/web/"

rollback() {
  local result=$?
  trap - ERR
  set +e
  if [[ -f "$BACKUP/app.jar" ]]; then
    cp -f "$BACKUP/app.jar" "$APP.rollback"
    mv -f "$APP.rollback" "$APP"
    cp -a "$BACKUP/web/." "$WEB/"
    systemctl restart jobb-shortlink
  fi
  echo "Deployment failed and rollback was attempted. Backup: $BACKUP" >&2
  exit "$result"
}
trap rollback ERR

systemctl stop jobb-shortlink
cp "$STAGE/app.jar" "$APP.new"
mv -f "$APP.new" "$APP"
for file in index.html app.js style.css; do
  cp "$STAGE/web/$file" "$WEB/.$file.new"
  mv -f "$WEB/.$file.new" "$WEB/$file"
done
systemctl start jobb-shortlink

healthy=0
for _ in $(seq 1 45); do
  if curl --silent --show-error --fail http://127.0.0.1:8080/actuator/health \
      | grep -q '"status":"UP"'; then
    healthy=1
    break
  fi
  sleep 2
done
[[ "$healthy" -eq 1 ]] || {
  journalctl -u jobb-shortlink -n 80 --no-pager >&2
  false
}

trap - ERR
printf 'Deployment succeeded. Release %s. Backup %s. Health UP.\n' "$RELEASE_ID" "$BACKUP"
