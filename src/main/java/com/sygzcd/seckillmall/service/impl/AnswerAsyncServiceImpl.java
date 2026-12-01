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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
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

    @Autowired
    private RankService rankService;

    private static final String ANSWER_QUEUE_KEY = "answer:queue";
    private static final String PROCESSING_QUEUE_KEY = "answer:queue:processing";
    /** 用户已答题目集合（Set 成员为 questionId）：首答判重，防止同一题重复提交重复加分 */
    private static final String ANSWERED_KEY_PREFIX = "answered:";
    private static final int BATCH_SIZE = 100;

    @Override
    public void submitAnswerAsync(Long userId, Long questionId, boolean correct) {
        // 基础参数校验：学习项目无题库表，至少拦截非法 ID（服务端判题需引入题库，受项目范围约束不做）
        if (questionId == null || questionId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }

        // 首答原子判定：SADD 对已存在的成员返回 0，天然防并发重复提交。
        // 必须同时挡在「入队」和「加分」两个动作之前——DB 唯一索引只能保证 answer_record 不重复，
        // 管不到排行榜 ZINCRBY；这里让"每题只答一次"的幂等约束同时覆盖记录与积分两个副作用。
        String answeredKey = ANSWERED_KEY_PREFIX + userId;
        Long added = stringRedisTemplate.opsForSet().add(answeredKey, questionId.toString());
        if (added == null || added == 0) {
            throw new BusinessException(ResultCode.ANSWER_REPEAT);
        }

        try {
            // 写入 Redis List 异步队列（使用 StringRedisTemplate 避免序列化问题）
            String data = userId + ":" + questionId + ":" + (correct ? 1 : 0);
            stringRedisTemplate.opsForList().rightPush(ANSWER_QUEUE_KEY, data);
        } catch (RuntimeException e) {
            // 入队失败：回滚首答标记，允许用户重试（补偿失败仅记录，不覆盖原始异常）
            try {
                stringRedisTemplate.opsForSet().remove(answeredKey, questionId.toString());
            } catch (RuntimeException ex) {
                log.error("回滚首答标记失败，用户ID: {}, 题目ID: {}", userId, questionId, ex);
            }
            throw e;
        }

        // 通过首答判定后更新排行榜积分。
        // 这里同步执行 ZINCRBY（亚毫秒级）而非走线程池：submit 接口要返回"最新积分"，
        // 异步加分存在读不到自己刚加的分竞态（首次答对会返回旧值/null）；Redis 单线程顺序执行，同步后读必见写。
        // 重活（批量落库）仍在 @Scheduled 定时任务异步完成，主线程阻塞可忽略。
        if (correct) {
            rankService.addScore(userId, 10);
        }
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