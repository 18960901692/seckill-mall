package com.sygzcd.seckillmall.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.sygzcd.seckillmall.common.AnswerMineDTO;
import com.sygzcd.seckillmall.common.AnswerSubmitResultDTO;
import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.QuestionDTO;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.entity.AnswerRecord;
import com.sygzcd.seckillmall.entity.Question;
import com.sygzcd.seckillmall.mapper.AnswerRecordMapper;
import com.sygzcd.seckillmall.mapper.QuestionMapper;
import com.sygzcd.seckillmall.service.AnswerAsyncService;
import com.sygzcd.seckillmall.service.AnswerService;
import com.sygzcd.seckillmall.service.RankService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 答题业务实现
 * 核心变化：判题权从客户端收归服务端——旧设计前端自判对错后上报 correct，
 * 抓包改参数即可刷积分；现在只上报「选了什么」，对错由题库表判定
 */
@Service
public class AnswerServiceImpl implements AnswerService {

    private static final Set<String> VALID_OPTIONS = new HashSet<>(Arrays.asList("A", "B", "C", "D"));

    @Autowired
    private QuestionMapper questionMapper;

    @Autowired
    private AnswerRecordMapper answerRecordMapper;

    @Autowired
    private AnswerAsyncService answerAsyncService;

    @Autowired
    private RankService rankService;

    @Override
    public List<QuestionDTO> listQuestions() {
        // 题量小（当前 16 道），全量下发；后续题库扩容可改随机抽题
        List<Question> questions = questionMapper.selectList(null);
        return questions.stream()
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    @Override
    public AnswerSubmitResultDTO submit(Long userId, Long questionId, String selected) {
        // 入参校验：题目必须存在，选项必须是 A-D
        if (questionId == null || questionId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        String choice = selected == null ? "" : selected.trim().toUpperCase();
        if (!VALID_OPTIONS.contains(choice)) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        Question question = questionMapper.selectById(questionId);
        if (question == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }

        // 服务端判题（不再信任客户端上报的 correct）
        boolean correct = question.getCorrectOption().trim().equalsIgnoreCase(choice);

        // 复用既有异步链路：首答判重（answered Set）→ 可靠队列 → 批量落库 → 答对异步加分
        // 重复作答会抛 ANSWER_REPEAT，与旧口径一致
        answerAsyncService.submitAnswerAsync(userId, questionId, correct);

        AnswerSubmitResultDTO result = new AnswerSubmitResultDTO();
        result.setCorrect(correct);
        result.setCorrectOption(question.getCorrectOption().trim().toUpperCase());
        result.setAnalysis(question.getAnalysis());
        // 加分是异步落 ZSet，此处读到的是提交后的最新快照（毫秒级延迟，展示可接受）
        result.setScore(rankService.getUserScore(userId));
        return result;
    }

    @Override
    public AnswerMineDTO mine(Long userId) {
        AnswerMineDTO dto = new AnswerMineDTO();
        // 已答题目：与首答判重同源的 Redis Set，口径一致无歧义
        Set<String> answered = answerAsyncService.getAnsweredQuestionIds(userId);
        dto.setAnsweredIds(answered.stream()
                .map(Long::parseLong)
                .sorted()
                .collect(Collectors.toList()));

        // 答对数：从落库表统计（批量落库最多滞后 5 秒，回显场景可接受）
        Long correctCount = answerRecordMapper.selectCount(new LambdaQueryWrapper<AnswerRecord>()
                .eq(AnswerRecord::getUserId, userId)
                .eq(AnswerRecord::getCorrect, 1));
        dto.setCorrectCount(correctCount == null ? 0 : correctCount);

        dto.setScore(rankService.getUserScore(userId));
        return dto;
    }

    private QuestionDTO toDto(Question question) {
        QuestionDTO dto = new QuestionDTO();
        dto.setId(question.getId());
        dto.setTitle(question.getTitle());
        dto.setOptions(Arrays.asList(
                question.getOptionA(),
                question.getOptionB(),
                question.getOptionC(),
                question.getOptionD()
        ));
        return dto;
    }
}
