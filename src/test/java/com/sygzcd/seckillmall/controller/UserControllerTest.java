package com.sygzcd.seckillmall.controller;

import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.service.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * UserController.register 纯单元测试（P2：注册接口无参数校验）
 *
 * 核心验证：
 * 1. 非法用户名（null/空/过短/空格/超长）→ 400 PARAM_ERROR，不调 service
 * 2. 非法密码（null/过短/超 72 字节）→ 400 PARAM_ERROR，不调 service
 * 3. 按 UTF-8 字节数而非字符数卡长度：25 个中文 = 75 字节，必须被拒
 * 4. 边界值（3/32 字符用户名、6/72 字节密码）放行并调用 service
 */
@ExtendWith(MockitoExtension.class)
class UserControllerTest {

    @InjectMocks
    private UserController controller;

    @Mock
    private UserService userService;

    @Nested
    @DisplayName("非法入参")
    class InvalidParams {

        @Test
        @DisplayName("非法用户名 → 400 PARAM_ERROR，且不调用 service")
        void invalidUsernameRejected() {
            String[] invalidNames = {
                    null,
                    "",
                    "ab",                          // 2 字符，低于 3
                    "has space",                   // 空格不在白名单
                    "bad-name!",                   // 特殊字符不在白名单
                    "a".repeat(33)                 // 33 字符，超过 32
            };
            for (String name : invalidNames) {
                assertThatThrownBy(() -> controller.register(name, "123456"))
                        .isInstanceOf(BusinessException.class)
                        .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                                .isEqualTo(ResultCode.PARAM_ERROR.getCode()));
            }
            verifyNoInteractions(userService);
        }

        @Test
        @DisplayName("非法密码 → 400 PARAM_ERROR，且不调用 service")
        void invalidPasswordRejected() {
            String[] invalidPasswords = {
                    null,
                    "12345",                       // 5 字节，低于 6
                    "a".repeat(73),                // 73 字节，超过 BCrypt 的 72 字节上限
                    "中".repeat(25)                // 25 个中文 = 75 字节，按字符数卡会漏掉
            };
            for (String password : invalidPasswords) {
                assertThatThrownBy(() -> controller.register("test_user", password))
                        .isInstanceOf(BusinessException.class)
                        .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                                .isEqualTo(ResultCode.PARAM_ERROR.getCode()));
            }
            verifyNoInteractions(userService);
        }
    }

    @Nested
    @DisplayName("合法入参")
    class ValidParams {

        @Test
        @DisplayName("正常注册 → 调用 service 一次")
        void validParamsPass() {
            controller.register("test_user_01", "123456");
            verify(userService).register("test_user_01", "123456");
        }

        @Test
        @DisplayName("边界值：3/32 字符用户名、6/72 字节密码均放行")
        void boundaryValuesPass() {
            controller.register("abc", "123456");
            controller.register("a".repeat(32), "b".repeat(72));
            verify(userService).register("abc", "123456");
            verify(userService).register("a".repeat(32), "b".repeat(72));
        }
    }
}
