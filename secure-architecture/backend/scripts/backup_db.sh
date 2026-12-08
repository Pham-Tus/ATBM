#!/usr/bin/env bash
# =====================================================================
# [YC 6] Sao lưu tự động định kỳ CSDL phòng trọ & công nợ (PostgreSQL)
#
# Lịch chạy (crontab của user "backup", KHÔNG phải root):
#   15 2 * * *  /opt/qlpt/scripts/backup_db.sh >> /var/log/qlpt-backup.log 2>&1   # hằng ngày 02:15
# Kết hợp với WAL archiving (archive_mode=on) để khôi phục tới một thời điểm (PITR).
#
# Chính sách 3-2-1: 3 bản, 2 loại lưu trữ, 1 bản ngoài máy chủ (object storage khác region, bật Object Lock).
# Mỗi bản sao lưu được: nén -> mã hóa bất đối xứng GPG (khóa công khai; khóa bí mật cất offline)
# -> kiểm tra checksum -> đẩy lên bucket backup riêng -> xóa bản cũ quá hạn.
# Thông tin đăng nhập DB lấy từ ~/.pgpass (chmod 600), không viết trong script.
# =====================================================================
set -euo pipefail

DB_NAME="${QLPT_DB_NAME:-qlpt}"
DB_HOST="${QLPT_DB_HOST:-127.0.0.1}"
DB_USER="${QLPT_BACKUP_DB_USER:-qlpt_backup}"          # role chỉ có quyền đọc
GPG_RECIPIENT="${QLPT_BACKUP_GPG_RECIPIENT:?thieu GPG recipient}"
BACKUP_DIR="${QLPT_BACKUP_DIR:-/var/backups/qlpt}"
REMOTE="${QLPT_BACKUP_REMOTE:-s3://qlpt-backups-offsite/db}"   # bucket private, bật versioning + Object Lock
RETENTION_DAYS="${QLPT_BACKUP_RETENTION_DAYS:-30}"

umask 077
mkdir -p "$BACKUP_DIR"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT="$BACKUP_DIR/qlpt_${STAMP}.dump.gpg"

# 1) Dump định dạng custom (nén sẵn, khôi phục chọn lọc được), mã hóa ngay trên stream -> không có file rõ trên đĩa
pg_dump -h "$DB_HOST" -U "$DB_USER" -d "$DB_NAME" --format=custom --compress=9 --no-owner \
  | gpg --batch --yes --trust-model always --encrypt --recipient "$GPG_RECIPIENT" --output "$OUT"

# 2) Checksum để phát hiện hỏng file
sha256sum "$OUT" > "$OUT.sha256"

# 3) Đẩy ra ngoài máy chủ (khác region)
aws s3 cp "$OUT" "$REMOTE/" --sse aws:kms
aws s3 cp "$OUT.sha256" "$REMOTE/" --sse aws:kms

# 4) Xoay vòng bản cục bộ
find "$BACKUP_DIR" -name 'qlpt_*.dump.gpg*' -mtime +"$RETENTION_DAYS" -delete

echo "[$(date -u +%FT%TZ)] Backup OK: $OUT"

# Kiểm tra khôi phục định kỳ (hàng tuần) trên máy staging – backup chưa từng restore thử = chưa có backup:
#   gpg --decrypt qlpt_XXXX.dump.gpg | pg_restore -d qlpt_restore_test --clean --if-exists
