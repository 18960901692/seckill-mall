package com.sygzcd.seckillmall.common;

import lombok.Data;

import java.util.List;

/**
 * 题目下发 DTO
 * 只含题干与选项，不含正确答案与解析——答案不能在作答前暴露给前端
 */
@Data
public class QuestionDTO {

    private Long id;

    private String title;

    /**
     * 选项列表，下标 0-3 对应 A-D
     */
    private List<String> options;
}
