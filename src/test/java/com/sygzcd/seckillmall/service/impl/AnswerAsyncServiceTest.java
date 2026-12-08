package com.sygzcd.seckillmall.service.impl;

import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.mapper.AnswerRecordMapper;
import com.sygzcd.seckillmall.service.RankService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * AnswerAsyncServiceImpl 纯单元测试（H-1：答题无限刷分 + P1：首答崩溃窗口）
 *
 * 核心验证：
 * 1. Lua 返回 0（已答过）→ 抛 3001 ANSWER_REPEAT
 * 2. Lua 返回 1（首次）→ 三条命令由脚本原子执行（判重+入队+加分），不额外调 rankService
 * 3. questionId 非法（null/<=0）→ 抛 400 PARAM_ERROR，且不碰 Redis
 * 4. 脚本入参 KEYS/ARGV 顺序正确（防止改脚本时参数错位）
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AnswerAsyncServiceTest {

    @InjectMocks
    private AnswerAsyncServiceImpl service;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private AnswerRecordMapper answerRecordMapper;

    @BeforeEach
    void setUp() {
        // Lua 脚本改造后，submit 路径走 stringRedisTemplate.execute(...)，不再用 opsForSet/opsForList
        when(stringRedisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L);
    }

    // ================================================================
    // 场景 1：Lua 返回 0（已答过）
    // ================================================================

    @Nested
    @DisplayName("H-1 刷分防护：首答判定")
    class DuplicatePrevention {

        @Test
        @DisplayName("Lua 返回 0 → 抛 3001 ANSWER_REPEAT")
        void repeatSubmissionThrows3001() {
            when(stringRedisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                    .thenReturn(0L);

            assertThatThrownBy(() -> service.submitAnswerAsync(1L, 100L, true))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                            .isEqualTo(ResultCode.ANSWER_REPEAT.getCode()));
        }

        @Test
        @DisplayName("Lua 返回 1（首次答对）→ 判重+入队+加分全部在脚本内完成")
        void firstTimeSubmissionExecutesScript() {
            service.submitAnswerAsync(1L, 100L, true);

            // 脚本入参：KEYS=[answered:1, answer:queue, rank:score]，ARGV=[100, 1:100:1, 10, 1]
            verify(stringRedisTemplate).execute(any(RedisScript.class),
                    eq(List.of("answered:1", "answer:queue", RankService.RANK_KEY)),
                    eq("100"), eq("1:100:1"), eq("10"), eq("1"));
        }

        @Test
        @DisplayName("答对传 ARGV[3]=10，答错传 0（Lua 内跳过 ZINCRBY）")
        void incorrectAnswerPassesZeroScore() {
            service.submitAnswerAsync(1L, 100L, false);

            verify(stringRedisTemplate).execute(any(RedisScript.class),
                    eq(List.of("answered:1", "answer:queue", RankService.RANK_KEY)),
                    eq("100"), eq("1:100:0"), eq("0"), eq("1"));
        }
    }

    // ================================================================
    // 场景 2：questionId 非法 → 抛 PARAM_ERROR，且不碰 Redis
    // ================================================================

    @Nested
    @DisplayName("参数校验")
    class ParamValidation {

        @Test
        @DisplayName("questionId=null → 400，不碰 Redis")
        void nullQuestionIdThrows() {
            assertThatThrownBy(() -> service.submitAnswerAsync(1L, null, true))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                            .isEqualTo(ResultCode.PARAM_ERROR.getCode()));
            verifyNoInteractions(stringRedisTemplate);
        }

        @Test
        @DisplayName("questionId<=0 → 400，不碰 Redis")
        void nonPositiveQuestionIdThrows() {
            assertThatThrownBy(() -> service.submitAnswerAsync(1L, -1L, true))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                            .isEqualTo(ResultCode.PARAM_ERROR.getCode()));
            verifyNoInteractions(stringRedisTemplate);
        }
    }

    // ================================================================
    // 场景 3：Redis 异常上抛（原子脚本不存在"标记残留但入队失败"的中间态）
    // ================================================================

    @Nested
    @DisplayName("Redis 异常上抛")
    class RedisFailure {

        @Test
        @DisplayName("execute 抛异常 → 原样上抛，不吞掉让用户误以为成功")
        void redisFailurePropagates() {
            when(stringRedisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                    .thenThrow(new RuntimeException("Redis 连接断开"));

            assertThatThrownBy(() -> service.submitAnswerAsync(1L, 100L, true))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Redis 连接断开");
        }
    }
}
