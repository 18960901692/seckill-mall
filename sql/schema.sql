-- 高并发学习商城秒杀系统数据库脚本
-- 数据库名：seckill_mall

CREATE DATABASE IF NOT EXISTS seckill_mall DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

USE seckill_mall;

-- 商品表（库存 + 乐观锁 version 字段）
CREATE TABLE IF NOT EXISTS product (
    id          BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '商品ID',
    name        VARCHAR(128) NOT NULL COMMENT '商品名',
    price       DECIMAL(10,2) NOT NULL COMMENT '价格',
    stock       INT NOT NULL COMMENT '当前库存',
    version     INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    hot         TINYINT DEFAULT 0 COMMENT '是否热点商品(1=永不过期)',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商品表';

-- 订单表（Redis防重key兜底幂等，uk_order_no唯一索引作最终兜底）
-- 订单采用状态机模型：0未支付 → 1已支付/2已取消，支持取消后重购
-- 金额字段为订单快照，下单时从商品表复制，避免商品调价影响历史订单
CREATE TABLE IF NOT EXISTS orders (
    id               BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '订单ID',
    order_no         VARCHAR(64) NOT NULL COMMENT '订单号(唯一，幂等)',
    user_id          BIGINT NOT NULL COMMENT '用户ID',
    product_id       BIGINT NOT NULL COMMENT '商品ID',
    status           TINYINT NOT NULL DEFAULT 0 COMMENT '订单状态: 0未支付 1已支付 2已取消',
    amount           DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '订单金额(下单时从商品表快照)',
    pay_time         DATETIME NULL COMMENT '支付时间',
    transaction_id   VARCHAR(64) NULL COMMENT '支付流水号(支付幂等唯一标识)',
    create_time      DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_order_no (order_no),
    UNIQUE KEY uk_transaction_id (transaction_id),
    KEY idx_product_ct (product_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表';

-- 用户+商品+状态复合索引，提升防重查询效率
-- 用于秒杀防重的 DB 兜底：SELECT ... WHERE user_id=? AND product_id=? AND status IN (0,1)
ALTER TABLE orders ADD INDEX idx_user_product_status (user_id, product_id, status);

-- 对账任务索引：支撑「超时未支付订单兜底取消」扫描 WHERE status=0 AND create_time < ?
-- 否则全局对账任务（OrderReconcileService）每次全表扫 orders，数据量大时成性能瓶颈
ALTER TABLE orders ADD INDEX idx_status_ct (status, create_time);

-- 有效订单唯一约束：同一用户对同一商品只能存在一笔未支付/已支付订单
-- 生成列：status IN (0,1) 时 = user_id-product_id；已取消订单为 NULL，不参与唯一约束，允许重新抢购
ALTER TABLE orders
    ADD COLUMN active_order_key VARCHAR(64)
        GENERATED ALWAYS AS (CASE WHEN status IN (0, 1) THEN CONCAT(user_id, '-', product_id) ELSE NULL END) STORED,
    ADD UNIQUE KEY uk_active_user_product (active_order_key);

-- 用户表（分布式 Session 关联，密码 BCrypt 加密存储）
CREATE TABLE IF NOT EXISTS user (
    id          BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '用户ID',
    username    VARCHAR(64) NOT NULL COMMENT '用户名',
    password    VARCHAR(128) NOT NULL COMMENT 'BCrypt 加密后密文',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

-- 答题记录表（Redis List 异步落库目标）
-- (user_id, question_id) 唯一索引用于消费幂等，防止 RPOPLPUSH 重复消费
CREATE TABLE IF NOT EXISTS answer_record (
    id          BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '记录ID',
    user_id     BIGINT NOT NULL COMMENT '用户ID',
    question_id BIGINT NOT NULL COMMENT '题目ID',
    correct     TINYINT NOT NULL COMMENT '是否正确: 0错误 1正确',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_user_question (user_id, question_id),
    KEY idx_user_ct (user_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='答题记录表';

-- 答题题库表（答案与解析不下发前端，提交后由服务端判题）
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

-- 初始化一个秒杀商品
INSERT INTO product (id, name, price, stock, version, hot)
VALUES (1001, 'Java并发编程实战课', 99.00, 100, 0, 1);

-- 初始化管理员用户（账号 admin / 密码 admin123，生产环境请立即修改）
INSERT INTO user (username, password)
VALUES ('admin', '$2a$10$WEMSnL1UAQQRMRZ962pSpe.yNqd0FojjtJtMPmQpdDrDuttnMW3lG');

-- 初始化题库（16 题，服务端判题用）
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
