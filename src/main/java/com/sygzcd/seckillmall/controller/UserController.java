package com.sygzcd.seckillmall.controller;

import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.Result;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.common.UserDTO;
import com.sygzcd.seckillmall.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

@Tag(name = "用户模块", description = "注册登录接口")
@RestController
@RequestMapping("/api/user")
public class UserController {

    /** 用户名白名单：3~32 位字母/数字/下划线。DB 是 VARCHAR(64)，留一半余量；挡住空格与特殊字符 */
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,32}$");
    /** BCrypt 只取密码前 72 字节，超出部分静默截断——必须在入口挡住，否则用户以为的完整密码并未生效 */
    private static final int MIN_PASSWORD_BYTES = 6;
    private static final int MAX_PASSWORD_BYTES = 72;

    @Autowired
    private UserService userService;

    @Operation(summary = "用户注册")
    @PostMapping("/register")
    public Result<Void> register(@RequestParam String username, @RequestParam String password) {
        validateRegisterParams(username, password);
        userService.register(username, password);
        return Result.success();
    }

    /**
     * 注册入参合法性校验：业务异常交 GlobalExceptionHandler 统一包装成 400 PARAM_ERROR。
     *
     * - 用户名走白名单正则：超长撞 VARCHAR(64) 会 500，特殊字符/空格也无业务意义；
     * - 密码按 UTF-8 字节数而非字符数卡 6~72：中文一个字 3 字节，按字符数卡会漏掉 BCrypt 截断问题。
     */
    private void validateRegisterParams(String username, String password) {
        if (username == null || !USERNAME_PATTERN.matcher(username).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "用户名需为 3~32 位字母、数字或下划线");
        }
        int passwordBytes = password == null ? 0 : password.getBytes(StandardCharsets.UTF_8).length;
        if (passwordBytes < MIN_PASSWORD_BYTES || passwordBytes > MAX_PASSWORD_BYTES) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "密码长度需为 6~72 字节（UTF-8 编码）");
        }
    }

    @Operation(summary = "用户登录")
    @PostMapping("/login")
    public Result<UserDTO> login(@RequestParam String username, @RequestParam String password) {
        UserDTO user = userService.login(username, password);
        return Result.success(user);
    }

    @Operation(summary = "获取当前用户")
    @GetMapping("/current")
    public Result<UserDTO> getCurrentUser() {
        UserDTO user = userService.getCurrentUser();
        return Result.success(user);
    }

    @Operation(summary = "退出登录")
    @PostMapping("/logout")
    public Result<Void> logout() {
        userService.logout();
        return Result.success();
    }
}
