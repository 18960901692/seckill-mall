package com.sygzcd.seckillmall.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 答题题库实体
 * 题目与正确答案下沉到服务端：前端只拿题目和选项（不含答案），提交选择由服务端判题，
 * 修复旧设计「前端自判对错后上报 correct」的信任缺陷
 */
@Data
@TableName("question")
public class Question {

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 题干
     */
    private String title;

    private String optionA;

    private String optionB;

    private String optionC;

    private String optionD;

    /**
     * 正确选项：A / B / C / D
     */
    private String correctOption;

    /**
     * 答案解析（提交后下发，答错也能学到）
     */
    private String analysis;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;
}
