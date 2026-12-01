package com.sygzcd.seckillmall.common;

import lombok.Data;

import java.util.List;

/**
 * 用户答题历史 DTO（GET /api/answer/mine）
 * 用于刷新页面后回显答题状态与积分，修复「刷新后进度全丢」的体验问题
 */
@Data
public class AnswerMineDTO {

    /**
     * 已作答的题目 ID 列表（来自 Redis 首答 Set，与判重口径一致）
     */
    private List<Long> answeredIds;

    /**
     * 累计答对题数（来自 answer_record 落库统计，最多滞后 5 秒）
     */
    private Long correctCount;

    /**
     * 当前总积分（Redis ZSet）
     */
    private Double score;
}
