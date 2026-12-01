package com.sygzcd.seckillmall.service;

import com.sygzcd.seckillmall.common.AnswerMineDTO;
import com.sygzcd.seckillmall.common.AnswerSubmitResultDTO;
import com.sygzcd.seckillmall.common.QuestionDTO;

import java.util.List;

/**
 * 答题业务服务：题库下发、服务端判题、答题历史
 */
public interface AnswerService {

    /**
     * 下发全部题目（不含正确答案与解析）
     */
    List<QuestionDTO> listQuestions();

    /**
     * 提交答案，服务端判题
     *
     * @param userId   当前登录用户
     * @param questionId 题目 ID
     * @param selected   用户选择的选项字母 A-D
     * @return 判题结果（对错 / 正确选项 / 解析 / 最新积分）；重复作答抛 ANSWER_REPEAT
     */
    AnswerSubmitResultDTO submit(Long userId, Long questionId, String selected);

    /**
     * 我的答题历史：已答题目 ID + 答对数 + 当前积分
     */
    AnswerMineDTO mine(Long userId);
}
