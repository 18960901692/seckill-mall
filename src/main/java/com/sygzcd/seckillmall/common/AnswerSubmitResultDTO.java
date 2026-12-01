package com.sygzcd.seckillmall.common;

import lombok.Data;

/**
 * 答题判题结果 DTO
 * 服务端判题后返回：对错、正确选项、解析、当前积分
 */
@Data
public class AnswerSubmitResultDTO {

    /**
     * 本题是否答对
     */
    private boolean correct;

    /**
     * 正确选项字母 A-D
     */
    private String correctOption;

    /**
     * 答案解析
     */
    private String analysis;

    /**
     * 当前总积分（答对 +10 已异步入榜，此处为最新值）
     */
    private Double score;
}
