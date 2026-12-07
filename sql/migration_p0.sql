-- ============================================================
-- P0 增量升级脚本（适用于已有数据的 seckill_mall 库）
--
-- 内容：
--   1. question 题库表 + 16 条种子数据
--   2. orders.active_order_key 生成列 + uk_active_user_product 唯一索引
--
-- 特性：
--   - 已存在的表、列、索引会自动跳过，可重复执行
--   - 建唯一索引前会先处理历史重复的“未支付”有效订单：
--     保留一笔（优先已支付，其次最早创建），其余置为已取消并回补商品库存
--   - 多笔“已支付”重复订单不会自动处理，脚本会在建唯一索引时报错，
--     需要人工核对退款/订单状态后再重试
--
-- 注意：
--   - 执行前请停止应用，并确认没有正在支付中的订单，避免误取消
--   - 建议用 mysql --default-character-set=utf8mb4 执行
-- ============================================================

SET NAMES utf8mb4;

USE seckill_mall;

-- ------------------------------------------------------------
-- 1. 题库表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS question (
    id             BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '题目ID',
    title          VARCHAR(255) NOT NULL COMMENT '题干',
    option_a       VARCHAR(255) NOT NULL COMMENT '选项A',
    option_b       VARCHAR(255) NOT NULL COMMENT '选项B',
    option_c       VARCHAR(255) NOT NULL COMMENT '选项C',
    option_d       VARCHAR(255) NOT NULL COMMENT '选项D',
    correct_option CHAR(1) NOT NULL COMMENT '正确选项: A/B/C/D',
    analysis       VARCHAR(500) DEFAULT NULL COMMENT '答案解析',
    create_time    DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='答题题库表';

-- 16 条种子题；已存在的 id 不覆盖，保证可重复执行
INSERT INTO question (id, title, option_a, option_b, option_c, option_d, correct_option, analysis) VALUES
(1, 'volatile 关键字能保证什么？', '原子性', '可见性和有序性', '互斥性', '事务性', 'B', 'volatile 保证变量的可见性，并通过内存屏障禁止指令重排序，但不保证复合操作的原子性。'),
(2, 'synchronized 修饰实例方法时，锁对象是什么？', '当前类的 Class 对象', '当前实例对象', '方法本身', '调用者线程', 'B', '修饰实例方法时锁的是 this，修饰静态方法时锁的是 Class 对象。'),
(3, 'ReentrantLock 相比 synchronized 不具备以下哪项能力？', '可中断获取锁', '公平锁', '退出代码块时自动释放锁', '超时获取锁', 'C', 'ReentrantLock 必须在 finally 中手动 unlock，synchronized 才会自动释放锁。'),
(4, 'ThreadPoolExecutor 的拒绝策略不包括？', 'AbortPolicy', 'CallerRunsPolicy', 'DiscardOldestPolicy', 'RetryPolicy', 'D', 'JDK 内置四种拒绝策略：Abort、CallerRuns、Discard、DiscardOldest，没有 RetryPolicy。'),
(5, '线程池核心线程已满且工作队列已满时，默认会？', '直接拒绝任务', '创建非核心线程', '阻塞等待队列空位', '丢弃任务', 'B', 'ThreadPoolExecutor 在核心线程满、队列满后才会扩容到 maximumPoolSize，再满才触发拒绝策略。'),
(6, 'CAS 的 ABA 问题通常用什么解决？', '加 synchronized 锁', '版本号或 AtomicStampedReference', 'volatile 关键字', 'ThreadLocal', 'B', 'AtomicStampedReference 通过附加版本号识别值被改回原值的情况，从而解决 ABA。'),
(7, 'Java 内存模型的 happens-before 规则不包括？', '程序顺序规则', '监视器锁规则', 'volatile 变量规则', 'CPU 缓存一致性规则', 'D', 'happens-before 是 JMM 定义的偏序规则；CPU 缓存一致性是硬件层面的机制，不属于该规则。'),
(8, 'Redis 实现分布式锁时，删除锁前校验 value 的主要目的是？', '提升删除性能', '防止误删其他线程持有的锁', '让锁提前过期', '兼容 Redis 集群', 'B', '锁的 value 使用唯一标识，删除前比对可避免锁过期后被其他线程获取、当前线程却误删他人锁。'),
(9, '缓存穿透的常见解决方案是？', '缓存雪崩', '布隆过滤器或空值缓存', '热点 key 永不过期', '主从复制', 'B', '缓存穿透是查询不存在的数据，布隆过滤器可提前拒绝，空值缓存可挡住重复穿透。'),
(10, 'MySQL InnoDB 默认事务隔离级别是？', 'READ UNCOMMITTED', 'READ COMMITTED', 'REPEATABLE READ', 'SERIALIZABLE', 'C', 'InnoDB 默认使用 REPEATABLE READ，并通过 MVCC 和间隙锁减少幻读。'),
(11, 'MySQL 乐观锁通常通过什么字段实现？', '自增主键', 'version 版本号', '唯一索引', '外键', 'B', '更新时带上 version 条件并递增，影响行数为 0 说明数据已被其他事务修改。'),
(12, 'RabbitMQ 实现延时消息的常见方式不包括？', 'TTL + 死信队列', '延时插件', '死信交换机', '直接轮询数据库', 'D', 'TTL + 死信队列或延时插件是常见方案；轮询数据库不属于消息队列的延时机制。'),
(13, 'ThreadLocal 使用不当最容易导致？', '内存泄漏', '死锁', '活锁', '线程饥饿', 'A', 'ThreadLocal 的 value 挂在 Thread 的 ThreadLocalMap 上，线程复用且未 remove 时可能造成内存泄漏。'),
(14, 'JDK 8 的 ConcurrentHashMap 主要采用什么保证并发安全？', '分段锁', 'CAS + synchronized 锁桶', '全局锁', '读写锁', 'B', 'JDK 8 改为数组 + 链表/红黑树，空桶 CAS 插入，冲突桶 synchronized，粒度细化到桶。'),
(15, '缓存雪崩通常指？', '大量缓存同一时间失效', '查询不存在的数据', '单个热点 key 失效', '缓存与数据库不一致', 'A', '大量 key 同时过期或 Redis 宕机，请求瞬间打到 DB；可通过随机 TTL、高可用和限流缓解。'),
(16, 'Spring 事务 @Transactional 默认在什么异常下回滚？', '所有异常', '仅受检异常', 'RuntimeException 和 Error', '仅 Error', 'C', '默认只对 RuntimeException 和 Error 回滚，受检异常需要显式配置 rollbackFor。')
ON DUPLICATE KEY UPDATE id = id;

-- ------------------------------------------------------------
-- 2. orders 增加有效订单生成列
-- ------------------------------------------------------------
SET @col_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'orders'
      AND COLUMN_NAME = 'active_order_key'
);

SET @ddl = IF(
    @col_exists = 0,
    'ALTER TABLE orders ADD COLUMN active_order_key VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN status IN (0, 1) THEN CONCAT(user_id, ''-'', product_id) ELSE NULL END) STORED',
    'SELECT ''active_order_key already exists'' AS message'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 3. 建唯一索引前，处理历史重复“未支付”有效订单
--    保留规则：同一 user_id + product_id 下，优先保留已支付，其次保留最早 id
--    被取消的重复未支付订单会回补商品库存和 version
-- ------------------------------------------------------------
DROP TEMPORARY TABLE IF EXISTS tmp_p0_dup_unpaid;

CREATE TEMPORARY TABLE tmp_p0_dup_unpaid AS
SELECT id, product_id
FROM (
    SELECT id,
           product_id,
           status,
           ROW_NUMBER() OVER (
               PARTITION BY active_order_key
               ORDER BY status DESC, id ASC
           ) AS rn
    FROM orders
    WHERE active_order_key IS NOT NULL
) t
WHERE t.rn > 1
  AND t.status = 0;

UPDATE orders o
JOIN tmp_p0_dup_unpaid d ON o.id = d.id
SET o.status = 2;

UPDATE product p
JOIN (
    SELECT product_id, COUNT(*) AS cnt
    FROM tmp_p0_dup_unpaid
    GROUP BY product_id
) d ON p.id = d.product_id
SET p.stock = p.stock + d.cnt,
    p.version = p.version + d.cnt;

DROP TEMPORARY TABLE IF EXISTS tmp_p0_dup_unpaid;

-- 多笔已支付有效订单无法自动处理，这里先列出，方便人工核对
SELECT 'WARNING: duplicate paid active orders, manual handling required' AS warning,
       user_id,
       product_id,
       COUNT(*) AS duplicate_count,
       GROUP_CONCAT(id ORDER BY id) AS order_ids
FROM orders
WHERE status = 1
GROUP BY user_id, product_id
HAVING COUNT(*) > 1;

-- ------------------------------------------------------------
-- 4. 创建有效订单唯一索引
-- ------------------------------------------------------------
SET @idx_exists = (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'orders'
      AND INDEX_NAME = 'uk_active_user_product'
);

SET @ddl = IF(
    @idx_exists = 0,
    'ALTER TABLE orders ADD UNIQUE KEY uk_active_user_product (active_order_key)',
    'SELECT ''uk_active_user_product already exists'' AS message'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 完成
SELECT 'migration_p0 completed' AS message;
