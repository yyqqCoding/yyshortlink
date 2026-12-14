-- Preserve the initial prototype tables before installing the documented schema.
RENAME TABLE sys_user TO legacy_v1_sys_user;
RENAME TABLE sys_user_identity TO legacy_v1_sys_user_identity;
RENAME TABLE link_group TO legacy_v1_link_group;
RENAME TABLE short_link TO legacy_v1_short_link;
RENAME TABLE link_access_log TO legacy_v1_link_access_log;
RENAME TABLE link_stats_hourly TO legacy_v1_link_stats_hourly;
RENAME TABLE link_stats_daily TO legacy_v1_link_stats_daily;
RENAME TABLE link_dimension_stats TO legacy_v1_link_dimension_stats;
RENAME TABLE link_visitor_daily TO legacy_v1_link_visitor_daily;
RENAME TABLE link_ip_daily TO legacy_v1_link_ip_daily;
RENAME TABLE export_task TO legacy_v1_export_task;
RENAME TABLE api_key TO legacy_v1_api_key;

CREATE TABLE sys_user (
    id BIGINT NOT NULL AUTO_INCREMENT,
    nickname VARCHAR(100) NOT NULL,
    avatar_url VARCHAR(1024) NULL,
    email VARCHAR(255) NULL,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '1正常, 0停用',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    last_login_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_user_identity (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider_user_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_provider_identity (provider, provider_user_id),
    UNIQUE KEY uk_user_id (user_id),
    CONSTRAINT fk_identity_user FOREIGN KEY (user_id) REFERENCES sys_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_group (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    name VARCHAR(50) COLLATE utf8mb4_0900_as_ci NOT NULL,
    is_default TINYINT NOT NULL DEFAULT 0,
    sort_order INT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    default_owner_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN is_default = 1 THEN user_id ELSE NULL END
    ) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_group_user_name (user_id, name),
    UNIQUE KEY uk_group_default_owner (default_owner_id),
    UNIQUE KEY uk_group_user_id (user_id, id),
    KEY idx_group_user_sort (user_id, sort_order, id),
    CONSTRAINT fk_group_user FOREIGN KEY (user_id)
        REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT chk_group_default CHECK (is_default IN (0, 1)),
    CONSTRAINT chk_group_sort CHECK (
        (is_default = 1 AND sort_order = 0) OR
        (is_default = 0 AND sort_order > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE short_link (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    short_code VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_url VARCHAR(4096) NOT NULL,
    name VARCHAR(100) NOT NULL,
    remark VARCHAR(500) NULL,
    status TINYINT NOT NULL DEFAULT 1,
    expire_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    deleted_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_short_code (short_code),
    KEY idx_link_owner_group (user_id, group_id, id),
    KEY idx_link_user_group_status (user_id, group_id, status, id),
    KEY idx_link_user_created (user_id, created_at, id),
    CONSTRAINT fk_link_owner_group FOREIGN KEY (user_id, group_id)
        REFERENCES link_group (user_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_link_code CHECK (CHAR_LENGTH(short_code) = 8),
    CONSTRAINT chk_link_status CHECK (status IN (0, 1, 2)),
    CONSTRAINT chk_link_deleted CHECK (
        (status = 2 AND deleted_at IS NOT NULL) OR
        (status IN (0, 1) AND deleted_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_access_log (
    id BIGINT NOT NULL AUTO_INCREMENT,
    event_id BINARY(16) NOT NULL,
    ingest_batch_id BINARY(16) NOT NULL,
    link_id BIGINT NOT NULL,
    visitor_id BINARY(16) NOT NULL,
    ip_hash BINARY(32) NULL,
    ip_masked VARCHAR(64) NULL,
    country VARCHAR(128) NOT NULL,
    province VARCHAR(128) NOT NULL,
    city VARCHAR(128) NOT NULL,
    browser VARCHAR(64) NOT NULL,
    os VARCHAR(64) NOT NULL,
    device VARCHAR(32) NOT NULL,
    carrier VARCHAR(128) NOT NULL,
    network VARCHAR(64) NOT NULL,
    source_domain VARCHAR(253) NOT NULL,
    user_agent VARCHAR(1024) NULL,
    access_time DATETIME(3) NOT NULL COMMENT 'UTC',
    stat_date DATE NOT NULL COMMENT 'business timezone',
    stat_hour TINYINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_id (event_id),
    KEY idx_link_access (link_id, access_time, id),
    KEY idx_ingest_batch (ingest_batch_id),
    CONSTRAINT chk_log_hour CHECK (stat_hour BETWEEN 0 AND 23)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_stats_hourly (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    stat_hour TINYINT UNSIGNED NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date, stat_hour),
    CONSTRAINT chk_stats_hour CHECK (stat_hour BETWEEN 0 AND 23)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_stats_daily (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    uv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    uip BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_dimension_stats (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    dimension_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dimension_value VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date, dimension_type, dimension_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_visitor_daily (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    visitor_id BINARY(16) NOT NULL,
    first_batch_id BINARY(16) NOT NULL,
    PRIMARY KEY (link_id, stat_date, visitor_id),
    KEY idx_visitor_batch (first_batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_ip_daily (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    ip_hash BINARY(32) NOT NULL,
    ip_masked VARCHAR(64) NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    first_batch_id BINARY(16) NOT NULL,
    PRIMARY KEY (link_id, stat_date, ip_hash),
    KEY idx_ip_batch (first_batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE export_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    export_type VARCHAR(32) NOT NULL,
    query_params JSON NOT NULL COMMENT '固定链接范围及查询条件',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    exported_rows BIGINT NOT NULL DEFAULT 0,
    file_path VARCHAR(512) NULL COMMENT '服务端相对路径',
    file_size BIGINT NULL,
    error_message VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    expire_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    active_user_id BIGINT GENERATED ALWAYS AS
        (CASE WHEN status IN ('PENDING','RUNNING') THEN user_id ELSE NULL END) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_active_user (active_user_id),
    KEY idx_user_created (user_id, created_at, id),
    KEY idx_status_expire (status, expire_at),
    CONSTRAINT chk_export_status CHECK (status IN
        ('PENDING','RUNNING','SUCCESS','FAILED','EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE api_key (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    key_hash BINARY(32) NOT NULL,
    key_prefix VARCHAR(13) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope TINYINT NOT NULL COMMENT '0=READ_ONLY, 1=READ_WRITE',
    status TINYINT NOT NULL DEFAULT 1 COMMENT '0=REVOKED, 1=ACTIVE',
    expire_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    revoked_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_key_hash (key_hash),
    KEY idx_user_status_expire (user_id, status, expire_at),
    KEY idx_user_created (user_id, created_at, id),
    CONSTRAINT fk_api_key_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
    CONSTRAINT ck_api_key_scope CHECK (scope IN (0,1)),
    CONSTRAINT ck_api_key_status CHECK (status IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


