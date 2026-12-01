package com.sygzcd.seckillmall.controller;

import com.sygzcd.seckillmall.common.AnswerMineDTO;
import com.sygzcd.seckillmall.common.AnswerSubmitResultDTO;
import com.sygzcd.seckillmall.common.QuestionDTO;
import com.sygzcd.seckillmall.common.Result;
import com.sygzcd.seckillmall.common.UserDTO;
import com.sygzcd.seckillmall.service.AnswerService;
import com.sygzcd.seckillmall.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "答题模块", description = "题库下发 / 服务端判题 / 答题历史")
@RestController
@RequestMapping("/api/answer")
public class AnswerController {

    @Autowired
    private AnswerService answerService;

    @Autowired
    private UserService userService;

    @Operation(summary = "下发题目列表", description = "只含题干与选项，不含正确答案与解析")
    @GetMapping("/questions")
    public Result<List<QuestionDTO>> listQuestions() {
        return Result.success(answerService.listQuestions());
    }

    @Operation(summary = "提交答案", description = "上报所选选项（A-D），服务端判题并返回正确答案与解析；重复作答返回 3001")
    @PostMapping("/submit")
    public Result<AnswerSubmitResultDTO> submitAnswer(
            @RequestParam Long questionId,
            @RequestParam String selected) {
        // /api/answer/** 已在 AuthInterceptor 拦截范围内，未登录会被拦截器以 HTTP 401 拦掉
        UserDTO user = userService.getCurrentUser();
        return Result.success(answerService.submit(user.getId(), questionId, selected));
    }

    @Operation(summary = "我的答题历史", description = "已答题目 ID + 答对数 + 当前积分，用于刷新页面后回显状态")
    @GetMapping("/mine")
    public Result<AnswerMineDTO> mine() {
        UserDTO user = userService.getCurrentUser();
        return Result.success(answerService.mine(user.getId()));
    }
}
