package com.sygzcd.seckillmall.service;

import java.util.List;
import java.util.Set;

public interface AnswerAsyncService {

    /**
     * 异步提交答题记录
     */
    void submitAnswerAsync(Long userId, Long questionId, boolean correct);

    /**
     * 查询用户已作答的题目 ID 集合（与首答判重同源：answered:{userId} Set）
     * 用于「我的答题记录」回显，保证与判重口径一致
     */
    Set<String> getAnsweredQuestionIds(Long userId);
}
