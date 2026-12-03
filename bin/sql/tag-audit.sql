-- ============================================
-- myBlog 标签数据排查（只读脚本）
-- 用途：排查非法字符标签、重复标签名、各标签被文章/回收站引用的数量
--
-- 注意：
--   1. 本脚本只包含 SELECT 查询，不会修改任何数据；
--   2. 执行前仍建议先备份数据库（例如导出 bin/myblog.sql 或 mysqldump）；
--   3. 适用 MySQL 8.0（utf8mb4_0900_ai_ci），可直接在 IDEA Database 控制台执行。
-- ============================================

-- 1. 非法字符标签：标签名包含双引号 / 单引号 / 尖括号 / 反斜杠 / 控制字符
--    新版标签校验要求满足 ^[\p{L}\p{N}_ .+#-]+$ 且长度 1-64，命中的标签需人工确认后处理
SELECT id,
       tagName,
       CHAR_LENGTH(tagName)                                        AS name_length,
       INSTR(tagName, CHAR(34)) > 0                                AS has_double_quote,
       INSTR(tagName, CHAR(39)) > 0                                AS has_single_quote,
       INSTR(tagName, '<') > 0 OR INSTR(tagName, '>') > 0          AS has_angle_bracket,
       INSTR(tagName, CHAR(92)) > 0                                AS has_backslash,
       tagName REGEXP '[[:cntrl:]]'                                AS has_control_char
FROM tag
WHERE INSTR(tagName, CHAR(34)) > 0
   OR INSTR(tagName, CHAR(39)) > 0
   OR INSTR(tagName, '<') > 0
   OR INSTR(tagName, '>') > 0
   OR INSTR(tagName, CHAR(92)) > 0
   OR tagName REGEXP '[[:cntrl:]]'
ORDER BY id;

-- 2. 重复标签名（忽略大小写与首尾空白），按重复数量倒序
SELECT LOWER(TRIM(tagName))                              AS normalized_name,
       COUNT(*)                                          AS duplicate_count,
       GROUP_CONCAT(id ORDER BY id)                      AS tag_ids,
       GROUP_CONCAT(tagName ORDER BY id SEPARATOR ' | ') AS tag_names
FROM tag
GROUP BY normalized_name
HAVING COUNT(*) > 1
ORDER BY duplicate_count DESC, normalized_name;

-- 3. 各标签被 blogs（正文）与 blogsbin（回收站）引用的数量
--    blog_count = 0 AND bin_count = 0 的标签属于孤儿标签，可人工确认后清理
SELECT t.id,
       t.tagName,
       (SELECT COUNT(*)
          FROM blogs b
         WHERE b.t_id IS NOT NULL
           AND JSON_CONTAINS(b.t_id, CAST(t.id AS CHAR), '$.tagList'))    AS blog_count,
       (SELECT COUNT(*)
          FROM blogsbin bb
         WHERE bb.t_id IS NOT NULL
           AND JSON_CONTAINS(bb.t_id, CAST(t.id AS CHAR), '$.tagList'))   AS bin_count
FROM tag t
ORDER BY blog_count DESC, bin_count DESC, t.id;
