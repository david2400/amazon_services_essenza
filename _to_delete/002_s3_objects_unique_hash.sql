-- ============================================================================
-- Migración: índice único (bucket_aws_id, content_hash) en s3_objects
-- ----------------------------------------------------------------------------
-- Fase 1 del plan de gestión documental. Ejecutar UNA VEZ contra la base `amazon`.
-- Es idempotente: se puede volver a ejecutar sin efectos.
--
-- Por qué: sin índice único, dos subidas simultáneas del mismo archivo crean dos
-- objetos físicos y la deduplicación falla después con "IncorrectResultSize".
--
-- Qué hace:
--   1. Libera el hash de los objetos ya borrados (soft delete): el código nuevo
--      reescribe content_hash = 'released-<id>' al liberar un objeto; los borrados
--      por la versión anterior aún tienen su hash real y bloquearían el índice.
--   2. Si hay objetos ACTIVOS duplicados (mismo bucket + hash), deja el de menor id,
--      repunta las referencias de amazon_s3_files a ese y marca los demás como
--      liberados. Sus archivos físicos quedan en S3 sin referencia: se listan al
--      final para borrarlos a mano o con la conciliación de la fase 4.
--   3. Crea el índice único si no existe (Hibernate ddl-auto=update intenta crearlo
--      al arrancar y falla en silencio si había duplicados).
-- ============================================================================

-- 1) Objetos ya borrados: liberar su hash.
UPDATE s3_objects
SET content_hash = CONCAT('released-', id_s3_object)
WHERE deleted = 1
  AND content_hash NOT LIKE 'released-%';

-- 2) Duplicados activos: elegir el objeto que se conserva por (bucket, hash).
DROP TEMPORARY TABLE IF EXISTS tmp_s3_dups;
CREATE TEMPORARY TABLE tmp_s3_dups AS
SELECT o.id_s3_object AS dup_id,
       k.keep_id,
       o.bucket_aws_id,
       o.object_key
FROM s3_objects o
JOIN (SELECT bucket_aws_id, content_hash, MIN(id_s3_object) AS keep_id
      FROM s3_objects
      WHERE deleted = 0
      GROUP BY bucket_aws_id, content_hash
      HAVING COUNT(*) > 1) k
  ON k.bucket_aws_id = o.bucket_aws_id
 AND k.content_hash = o.content_hash
WHERE o.deleted = 0
  AND o.id_s3_object <> k.keep_id;

-- Objetos físicos que quedarán sin referencia (para borrarlos de S3 después).
SELECT d.dup_id, d.bucket_aws_id, d.object_key AS clave_s3_huerfana
FROM tmp_s3_dups d;

-- Repuntar las referencias de los duplicados al objeto que se conserva.
UPDATE amazon_s3_files f
JOIN tmp_s3_dups d ON f.s3_object_id = d.dup_id
JOIN s3_objects keep ON keep.id_s3_object = d.keep_id
SET f.s3_object_id = keep.id_s3_object,
    f.`key`        = keep.object_key,
    f.e_tag        = keep.e_tag,
    f.s3_url       = keep.s3_url;

-- Liberar los duplicados.
UPDATE s3_objects o
JOIN tmp_s3_dups d ON o.id_s3_object = d.dup_id
SET o.content_hash = CONCAT('released-', o.id_s3_object),
    o.deleted      = 1;

DROP TEMPORARY TABLE IF EXISTS tmp_s3_dups;

-- 3) Índice único (si no existe).
SET @idx := (
    SELECT INDEX_NAME
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 's3_objects'
      AND INDEX_NAME = 'uk_s3_objects_bucket_hash'
    LIMIT 1
);
SET @sql := IF(@idx IS NULL,
               'ALTER TABLE s3_objects ADD CONSTRAINT uk_s3_objects_bucket_hash UNIQUE (bucket_aws_id, content_hash)',
               'SELECT "uk_s3_objects_bucket_hash ya existe"');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Verificación: debe devolver 0 filas.
SELECT bucket_aws_id, content_hash, COUNT(*) AS n
FROM s3_objects
GROUP BY bucket_aws_id, content_hash
HAVING COUNT(*) > 1;
