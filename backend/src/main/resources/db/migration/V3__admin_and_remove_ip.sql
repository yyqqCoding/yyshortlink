CREATE TABLE admin_credential (
 singleton_id TINYINT NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL UNIQUE,
 username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
 password_hash VARCHAR(100) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 CONSTRAINT chk_single_admin CHECK (singleton_id=1),
 CONSTRAINT fk_admin_user FOREIGN KEY (user_id) REFERENCES sys_user(id)
);
ALTER TABLE link_access_log DROP COLUMN ip_hash, DROP COLUMN ip_masked,
 DROP COLUMN country, DROP COLUMN province, DROP COLUMN city,
 DROP COLUMN carrier, DROP COLUMN network;
ALTER TABLE link_stats_daily DROP COLUMN uip;
DROP TABLE link_ip_daily;
DELETE FROM link_dimension_stats WHERE dimension_type IN ('COUNTRY','PROVINCE','CITY','CARRIER','NETWORK');
