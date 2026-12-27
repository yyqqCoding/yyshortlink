-- 旧记录和未指定类型的写入继续执行失效。仅新建的短码可以只补 Bloom 索引。
ALTER TABLE cache_invalidation
    ADD COLUMN needs_eviction TINYINT NOT NULL DEFAULT 1;
