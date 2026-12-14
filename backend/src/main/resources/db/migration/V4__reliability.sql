CREATE TABLE cache_invalidation (
 short_code CHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_cache_pending(updated_at)
);
ALTER TABLE admin_credential ADD COLUMN session_version CHAR(36) NOT NULL DEFAULT '0';
CREATE TABLE analytics_rejected_event (
 message_id VARCHAR(200) CHARACTER SET ascii NOT NULL PRIMARY KEY,
 reason VARCHAR(64) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
