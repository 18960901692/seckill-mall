package com.sygzcd.seckillmall.controller;

import com.sygzcd.seckillmall.entity.Orders;
import com.sygzcd.seckillmall.service.AlipayService;
import com.sygzcd.seckillmall.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PayController.notify 纯单元测试（P2：金额校验可因字段缺失而跳过）
 *
 * 核心验证：
 * 1. 金额字段缺失 → 返回 failure，且不流转订单状态
 * 2. 金额不符 → 返回 failure，不流转
 * 3. 金额格式非法 → 返回 failure，不流转
 * 4. 金额一致 → 返回 success，流转一次
 */
@ExtendWith(MockitoExtension.class)
class PayControllerTest {

    @InjectMocks
    private PayController controller;

    @Mock
    private AlipayService alipayService;

    @Mock
    private OrderService orderService;

    @Mock
    private HttpServletRequest request;

    private static final String ORDER_NO = "ORDER202612080001";
    private static final String TRADE_NO = "TRADE123456";

    /** 构造订单：本地金额 99.00 */
    private Orders order() {
        Orders o = new Orders();
        o.setOrderNo(ORDER_NO);
        o.setAmount(new BigDecimal("99.00"));
        return o;
    }

    /**
     * 让 mock 的 request 从 params 读参数，模拟支付宝回调的参数集合
     */
    private void stubRequest(Map<String, String> params) {
        when(request.getParameterNames())
                .thenAnswer(inv -> Collections.enumeration(params.keySet()));
        when(request.getParameter(anyString()))
                .thenAnswer(inv -> params.get(inv.getArgument(0, String.class)));
    }

    /** 构造已验签、成功状态的基础回调参数 */
    private Map<String, String> baseParams() {
        Map<String, String> params = new HashMap<>();
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("out_trade_no", ORDER_NO);
        params.put("trade_no", TRADE_NO);
        return params;
    }

    @BeforeEach
    void setUp() {
        when(alipayService.verifyNotify(org.mockito.ArgumentMatchers.anyMap())).thenReturn(true);
        when(orderService.getByOrderNo(ORDER_NO)).thenReturn(order());
    }

    @Test
    @DisplayName("金额字段缺失 → failure，不流转订单状态")
    void missingAmountReturnsFailure() {
        Map<String, String> params = baseParams();  // 故意不放 total_amount
        stubRequest(params);

        String result = controller.notify(request);

        assertThat(result).isEqualTo("failure");
        verify(orderService, never()).markPaidByAlipay(anyString(), anyString());
    }

    @Test
    @DisplayName("金额为空串 → failure，不流转订单状态")
    void blankAmountReturnsFailure() {
        Map<String, String> params = baseParams();
        params.put("total_amount", "   ");
        stubRequest(params);

        assertThat(controller.notify(request)).isEqualTo("failure");
        verify(orderService, never()).markPaidByAlipay(anyString(), anyString());
    }

    @Test
    @DisplayName("金额不符 → failure，不流转订单状态")
    void mismatchedAmountReturnsFailure() {
        Map<String, String> params = baseParams();
        params.put("total_amount", "50.00");
        stubRequest(params);

        assertThat(controller.notify(request)).isEqualTo("failure");
        verify(orderService, never()).markPaidByAlipay(anyString(), anyString());
    }

    @Test
    @DisplayName("金额格式非法 → failure，不流转订单状态")
    void malformedAmountReturnsFailure() {
        Map<String, String> params = baseParams();
        params.put("total_amount", "not-a-number");
        stubRequest(params);

        assertThat(controller.notify(request)).isEqualTo("failure");
        verify(orderService, never()).markPaidByAlipay(anyString(), anyString());
    }

    @Test
    @DisplayName("金额一致 → success，流转订单状态一次")
    void matchedAmountReturnsSuccess() {
        Map<String, String> params = baseParams();
        params.put("total_amount", "99.00");
        stubRequest(params);

        assertThat(controller.notify(request)).isEqualTo("success");
        verify(orderService).markPaidByAlipay(ORDER_NO, TRADE_NO);
    }
}
