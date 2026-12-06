#!/usr/bin/env bash
# 운영 DB(EC2 안 MySQL) 매일 백업을 설치한다. 서버에서 한 번 실행: sudo bash install-db-backup.sh
# - stock-db-backup: 매일 04:00 KST(수집 시간과 겹치지 않음) mysqldump → /var/backups/stock-dashboard, 7일 보관.
# - stock-db-restore-drill: 최신 백업을 임시 DB 에 복원해 운영과 행 수를 나란히 보여 주고 임시 DB 를 지운다.
# 서버가 통째로 사라질 때를 대비한 서버 밖 보관은 EBS 스냅샷(Data Lifecycle Manager)이 맡는다. docs/DB_SCHEMA.md 참고.
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "sudo 로 실행하십시오."; exit 1; }
command -v mysqldump >/dev/null || { echo "mysqldump 가 없습니다: apt install -y mysql-client-8.0"; exit 1; }
install -d -m 700 /var/backups/stock-dashboard

cat > /usr/local/bin/stock-db-backup <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
E=/etc/stock-dashboard.env
v() { grep -m1 "^$1=" "$E" | cut -d= -f2-; }
URL=$(v DB_URL)
HOST=$(echo "$URL" | sed -E 's#jdbc:mysql://([^:/?]+).*#\1#')
PORT=$(echo "$URL" | sed -nE 's#jdbc:mysql://[^:/?]+:([0-9]+).*#\1#p'); PORT=${PORT:-3306}
DB=$(echo "$URL" | sed -E 's#jdbc:mysql://[^/]+/([^?]+).*#\1#')
export MYSQL_PWD="$(v DB_PASSWORD)"
umask 077
D=/var/backups/stock-dashboard
F="$D/$DB-$(date +%Y%m%d-%H%M).sql.gz"
# 끝까지 성공한 파일만 남긴다(중간에 실패하면 .tmp 만 지워진다).
trap 'rm -f "$F.tmp"' EXIT
mysqldump -h "$HOST" -P "$PORT" -u "$(v DB_USERNAME)" --single-transaction --quick --no-tablespaces \
  --skip-triggers --set-gtid-purged=OFF "$DB" | gzip > "$F.tmp"
gzip -t "$F.tmp"
mv "$F.tmp" "$F"
find "$D" -name '*.sql.gz' -mtime +6 -delete
echo "백업 완료: $F ($(du -h "$F" | cut -f1)), 남은 디스크 $(df -h "$D" | awk 'NR==2{print $4}')"
EOF

cat > /usr/local/bin/stock-db-restore-drill <<'EOF'
#!/usr/bin/env bash
# 관리자 계정으로 임시 DB 를 만들고, 끝나면(실패해도) 지운다.
# 관리자 접속: /etc/mysql/debian.cnf 가 있으면 그것, 없으면 MySQL root 비밀번호를 한 번 묻는다.
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "sudo 로 실행하십시오."; exit 1; }
umask 077
CNF=/etc/mysql/debian.cnf
if [ ! -r "$CNF" ]; then
  read -r -s -p "MySQL root 비밀번호: " PW; echo
  CNF=$(mktemp); printf '[client]\nuser=root\npassword="%s"\n' "$PW" > "$CNF"; unset PW
fi
m() { mysql --defaults-file="$CNF" "$@"; }
cleanup() { m -e "DROP DATABASE IF EXISTS stock_restore_drill" && echo "임시 DB 삭제"; [ "$CNF" = /etc/mysql/debian.cnf ] || rm -f "$CNF"; }
E=/etc/stock-dashboard.env
LIVE=$(grep -m1 '^DB_URL=' "$E" | cut -d= -f2- | sed -E 's#jdbc:mysql://[^/]+/([^?]+).*#\1#')
F=$(ls -1t /var/backups/stock-dashboard/*.sql.gz | head -1)
T=stock_restore_drill
trap cleanup EXIT
m -e "DROP DATABASE IF EXISTS $T; CREATE DATABASE $T"
echo "복원 중: $F"
gunzip -c "$F" | m "$T"
printf '%-24s %12s %12s\n' 테이블 백업 운영
for t in $(m -N -e "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$T' ORDER BY 1"); do
  printf '%-24s %12s %12s\n' "$t" "$(m -N -e "SELECT COUNT(*) FROM \`$T\`.\`$t\`")" "$(m -N -e "SELECT COUNT(*) FROM \`$LIVE\`.\`$t\`")"
done
echo "복원 성공. 백업 뒤 새로 쌓인 만큼만 운영 쪽이 많으면 정상입니다."
EOF
chmod 700 /usr/local/bin/stock-db-backup /usr/local/bin/stock-db-restore-drill

cat > /etc/systemd/system/stock-db-backup.service <<'EOF'
[Unit]
Description=stock-dashboard DB backup

[Service]
Type=oneshot
ExecStart=/usr/local/bin/stock-db-backup
Nice=10
IOSchedulingClass=idle
EOF

cat > /etc/systemd/system/stock-db-backup.timer <<'EOF'
[Unit]
Description=stock-dashboard DB backup daily 04:00 KST

[Timer]
OnCalendar=*-*-* 04:00:00 Asia/Seoul
Persistent=true

[Install]
WantedBy=timers.target
EOF

systemctl daemon-reload
systemctl enable --now stock-db-backup.timer
echo "== 첫 백업 실행"
systemctl start stock-db-backup.service
journalctl -u stock-db-backup.service -n 3 --no-pager -o cat
systemctl list-timers stock-db-backup.timer --no-pager
