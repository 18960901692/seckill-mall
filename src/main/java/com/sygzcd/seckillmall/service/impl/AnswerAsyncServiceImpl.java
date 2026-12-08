package com.sygzcd.seckillmall.service.impl;

import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.entity.AnswerRecord;
import com.sygzcd.seckillmall.mapper.AnswerRecordMapper;
import com.sygzcd.seckillmall.service.AnswerAsyncService;
import com.sygzcd.seckillmall.service.RankService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * 答题异步服务
 * 采用 Redis List 缓冲 + 定时批量落库，避免频繁 DB 写入
 * 可靠队列设计：RPOPLPUSH 原子迁移 + processing 队列恢复 + DB 唯一索引幂等
 */
@Slf4j
@Service
public class AnswerAsyncServiceImpl implements AnswerAsyncService {

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private AnswerRecordMapper answerRecordMapper;

    private static final String ANSWER_QUEUE_KEY = "answer:queue";
    private static final String PROCESSING_QUEUE_KEY = "answer:queue:processing";
    /** 用户已答题目集合（Set 成员为 questionId）：首答判重，防止同一题重复提交重复加分 */
    private static final String ANSWERED_KEY_PREFIX = "answered:";
    private static final int BATCH_SIZE = 100;
    /** 答对一题的积分，与旧实现 rankService.addScore(userId, 10) 保持一致 */
    private static final String SCORE_PER_CORRECT = "10";

    /**
     * 首答判定 + 入队 + 加分三步原子化 Lua（消除旧实现"标记残留、数据丢失"的崩溃窗口）。
     *
     * 旧实现是三条独立 Redis 命令：SADD → RPUSH → ZINCRBY，若进程在 SADD 成功之后、
     * RPUSH 之前崩溃（或 RPUSH 抛连接异常且补偿 SREM 也失败），answered 标记会残留，
     * 题目记录在队列/DB 里都不存在，用户被迫永久无法重答，积分也丢了。
     *
     * 现在三步放进一个脚本由 Redis 单线程原子执行：要么全做，要么全不做。
     *  - KEYS[1]=answered:{userId} (Set)，KEYS[2]=answer:queue (List)，KEYS[3]=rank:score (ZSet)
     *  - 返回 0：SADD 返回 0（已答过），入队/加分都不执行 → Java 侧抛 ANSWER_REPEAT
     *  - 返回 1：首次作答，入队完成，答对时同步 ZINCRBY（保证 submit 接口紧接着读到的就是最新积分）
     */
    private static final RedisScript<Long> SUBMIT_SCRIPT = new DefaultRedisScript<>(
            "local added = redis.call('SADD', KEYS[1], ARGV[1]) " +
            "if added == 0 then " +
            "  return 0 " +
            "end " +
            "redis.call('RPUSH', KEYS[2], ARGV[2]) " +
            "if tonumber(ARGV[3]) > 0 then " +
            "  redis.call('ZINCRBY', KEYS[3], ARGV[3], ARGV[4]) " +
            "end " +
            "return 1", Long.class);

    @Override
    public void submitAnswerAsync(Long userId, Long questionId, boolean correct) {
        // 基础参数校验：学习项目无题库表，至少拦截非法 ID（服务端判题需引入题库，受项目范围约束不做）
        if (questionId == null || questionId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }

        // 首答判定 + 入队 + 加分交给 Lua 原子执行，杜绝"标记残留但队列/积分都没写"的崩溃窗口。
        // 参数顺序与 SUBMIT_SCRIPT 的 ARGV 一一对应，改动任一处必须同步改另一处。
        String answeredKey = ANSWERED_KEY_PREFIX + userId;
        String data = userId + ":" + questionId + ":" + (correct ? 1 : 0);
        Long result = stringRedisTemplate.execute(
                SUBMIT_SCRIPT,
                Arrays.asList(answeredKey, ANSWER_QUEUE_KEY, RankService.RANK_KEY),
                questionId.toString(),          // ARGV[1] SADD 成员
                data,                            // ARGV[2] RPUSH 入队数据
                correct ? SCORE_PER_CORRECT : "0", // ARGV[3] 加分（答错为 0，Lua 内跳过 ZINCRBY）
                userId.toString()                // ARGV[4] ZINCRBY member
        );

        // 0 = 题目已答过（SADD 命中），Lua 已保证未入队未加分；1 = 首次作答，三步都完成
        if (result != null && result == 0L) {
            throw new BusinessException(ResultCode.ANSWER_REPEAT);
        }
        // result == null 属于 Redis 异常路径（execute 通常直接抛异常），保守当作失败上抛，
        // 绝不吞掉让用户以为成功——重活（批量落库）仍由 @Scheduled 定时任务异步完成。
    }

    @Override
    public Set<String> getAnsweredQuestionIds(Long userId) {
        Set<String> members = stringRedisTemplate.opsForSet().members(ANSWERED_KEY_PREFIX + userId);
        return members == null ? java.util.Collections.emptySet() : members;
    }

    /**
     * 定时批量落库答题记录
     * 每 5 秒自动执行一次，单次最多处理 100 条
     * 执行顺序：先恢复 processing 队列数据 → 再处理主队列新数据
     */
    @Scheduled(fixedDelay = 5000)
    public void scheduledBatchSave() {
        // 1. 先恢复 processing 队列中残留的数据（上次落库失败或宕机导致）
        recoverProcessingQueue();

        // 2. 再处理主队列中的新数据
        consumeMainQueue();
    }

    /**
     * 恢复处理队列中的残留数据
     * 使用 range 窥探（不弹出），落库成功后再删除，避免恢复过程中数据丢失
     * (user_id, question_id) 唯一索引保证幂等，重复消费不会产生重复数据
     */
    private void recoverProcessingQueue() {
        // 窥探处理队列中的数据（不弹出，防止恢复失败后丢失）
        List<String> rawData = stringRedisTemplate.opsForList()
                .range(PROCESSING_QUEUE_KEY, 0, BATCH_SIZE - 1);
        if (rawData == null || rawData.isEmpty()) {
            return;
        }

        List<AnswerRecord> records = parseRecords(rawData);
        if (records.isEmpty()) {
            // 本批次全部为不可解析的脏数据：逐条清理，避免阻塞后续正常数据，绝不整体清空队列
            for (String data : rawData) {
                stringRedisTemplate.opsForList().remove(PROCESSING_QUEUE_KEY, 1, data);
            }
            log.warn("处理队列本批次 {} 条均为格式异常数据，已逐条清理", rawData.size());
            return;
        }

        try {
            answerRecordMapper.insertBatch(records);
            // 落库成功，从处理队列中删除已恢复的数据
            for (String data : rawData) {
                stringRedisTemplate.opsForList().remove(PROCESSING_QUEUE_KEY, 1, data);
            }
            log.info("处理队列恢复 {} 条答题记录", records.size());
        } catch (Exception e) {
            // M-5：insertBatch 用 ON DUPLICATE KEY UPDATE 幂等忽略，不会抛 DuplicateKeyException，
            // 故无需单独 catch；其余异常（DB 不可用等）下数据留在处理队列，下次定时任务继续重试
            log.error("处理队列恢复失败，{} 条记录等待下次重试", records.size(), e);
        }
    }

    /**
     * 消费主队列中的新数据
     * 使用 RPOPLPUSH 原子操作：从主队列取出并移到处理队列
     * 即使应用在落库前崩溃，数据也在处理队列中不会丢失
     */
    private void consumeMainQueue() {
        List<AnswerRecord> records = new ArrayList<>(BATCH_SIZE);
        List<String> rawData = new ArrayList<>(BATCH_SIZE);

        for (int i = 0; i < BATCH_SIZE; i++) {
            String data = stringRedisTemplate.opsForList()
                    .rightPopAndLeftPush(ANSWER_QUEUE_KEY, PROCESSING_QUEUE_KEY);
            if (data == null) {
                break;
            }
            rawData.add(data);
            // M-5：与 recoverProcessingQueue/parseRecords 保持同一容错口径，
            // 单条脏数据只清理自身（它已被 RPOPLPUSH 移到 processing 队列），不能让整轮定时任务中断
            try {
                String[] parts = data.split(":");
                AnswerRecord record = new AnswerRecord();
                record.setUserId(Long.parseLong(parts[0]));
                record.setQuestionId(Long.parseLong(parts[1]));
                record.setCorrect(Integer.parseInt(parts[2]));
                records.add(record);
            } catch (Exception parseEx) {
                stringRedisTemplate.opsForList().remove(PROCESSING_QUEUE_KEY, 1, data);
                log.warn("解析答题记录失败，跳过并从处理队列清理: {}", data, parseEx);
            }
        }

        if (records.isEmpty()) {
            return;
        }

        try {
            answerRecordMapper.insertBatch(records);
            // 落库成功，从处理队列中删除已落库的数据
            for (String data : rawData) {
                stringRedisTemplate.opsForList().remove(PROCESSING_QUEUE_KEY, 1, data);
            }
            log.info("批量落库 {} 条答题记录", records.size());
        } catch (Exception e) {
            // M-5：ON DUPLICATE KEY UPDATE 已幂等忽略重复，不会抛 DuplicateKeyException；
            // 其余异常（DB 不可用等）下数据留在处理队列，下次定时任务通过 recoverProcessingQueue 恢复
            log.error("批量落库失败，{} 条记录留在处理队列等待补偿", records.size(), e);
        }
    }

    /**
     * 将原始数据解析为 AnswerRecord 列表
     * 数据格式：userId:questionId:correct
     */
    private List<AnswerRecord> parseRecords(List<String> rawData) {
        List<AnswerRecord> records = new ArrayList<>(rawData.size());
        for (String data : rawData) {
            try {
                String[] parts = data.split(":");
                AnswerRecord record = new AnswerRecord();
                record.setUserId(Long.parseLong(parts[0]));
                record.setQuestionId(Long.parseLong(parts[1]));
                record.setCorrect(Integer.parseInt(parts[2]));
                records.add(record);
            } catch (Exception e) {
                log.warn("解析答题记录失败，跳过: {}", data, e);
            }
        }
        return records;
    }
}