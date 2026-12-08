package com.sygzcd.seckillmall.controller;

import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.PayQueryResultDTO;
import com.sygzcd.seckillmall.common.PrepayResultDTO;
import com.sygzcd.seckillmall.common.Result;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.entity.Orders;
import com.sygzcd.seckillmall.service.AlipayService;
import com.sygzcd.seckillmall.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;

/**
 * 支付宝沙箱支付控制器（当面付扫码）
 *
 * - precreate / query 走正常登录态（AuthInterceptor），需校验订单归属
 * - notify 是支付宝服务器回调，无 Session，已从登录/黑名单拦截器排除，靠验签防伪造
 */
@Slf4j
@RestController
@RequestMapping("/api/pay")
@Tag(name = "支付模块（支付宝沙箱）", description = "扫码支付预下单、查单、异步通知")
public class PayController {

    @Autowired
    private AlipayService alipayService;

    @Autowired
    private OrderService orderService;

    /**
     * 预下单：生成本地订单对应的支付宝二维码
     */
    @Operation(summary = "预下单生成支付二维码")
    @PostMapping("/precreate")
    public Result<PrepayResultDTO> precreate(@RequestParam String orderNo, HttpServletRequest request) {
        Orders order = requireOwnOrder(orderNo, request);
        // 只支付未支付订单
        if (order.getStatus() != 0) {
            throw new BusinessException(ResultCode.ORDER_ALREADY_HANDLED);
        }
        return Result.success(alipayService.precreate(order));
    }

    /**
     * 主动查单：前端轮询，查到支付成功后流转本地订单状态
     */
    @Operation(summary = "查询支付结果（轮询）")
    @GetMapping("/query")
    public Result<PayQueryResultDTO> query(@RequestParam String orderNo, HttpServletRequest request) {
        requireOwnOrder(orderNo, request);
        return Result.success(alipayService.query(orderNo));
    }

    /**
     * 查询支付配置状态：前端可据此提示"未配置密钥"
     */
    @Operation(summary = "支付模块是否可用")
    @GetMapping("/configured")
    public Result<Boolean> configured() {
        return Result.success(alipayService.isConfigured());
    }

    /**
     * 支付宝异步通知回调（无 Session）
     * 必须验签；验签通过后流转订单状态；返回 "success" 告知支付宝不要再重试
     *
     * 注意：本地开发支付宝服务器访问不到 localhost，此接口收不到回调，
     * 前端走 query 轮询即可。部署到公网并配置 notify_url 后自动生效。
     */
    @Operation(summary = "支付宝异步通知（需验签）")
    @PostMapping("/notify")
    public String notify(HttpServletRequest request) {
        Map<String, String> params = new HashMap<>();
        Enumeration<String> names = request.getParameterNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            params.put(name, request.getParameter(name));
        }

        // 1. 验签：防止伪造回调
        if (!alipayService.verifyNotify(params)) {
            log.warn("支付宝异步通知验签失败，忽略，参数: {}", params.keySet());
            return "failure";
        }

        // 2. 校验交易状态 + 金额 + 商户订单号
        String tradeStatus = params.get("trade_status");
        String orderNo = params.get("out_trade_no");
        String tradeNo = params.get("trade_no");
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            log.info("支付宝通知非成功状态，忽略: {}, 订单号: {}", tradeStatus, orderNo);
            return "success";
        }

        Orders order = orderService.getByOrderNo(orderNo);
        if (order == null) {
            log.warn("支付宝通知订单不存在: {}", orderNo);
            return "failure";
        }
        // 金额校验：缺失即失败，绝不能因为字段缺失而绕过校验直接放行。
        // 回调已过验签、TRADE_SUCCESS 必带金额，这里做的是防御纵深——
        // 一旦字段缺失就返回 failure 让支付宝重试，同时阻止任何状态流转。
        try {
            String notifyAmount = params.get("total_amount");
            if (notifyAmount == null || notifyAmount.isBlank()) {
                log.error("支付宝通知缺少金额字段，订单号: {}", orderNo);
                return "failure";
            }
            if (order.getAmount().compareTo(new java.math.BigDecimal(notifyAmount)) != 0) {
                log.error("支付宝通知金额不符，订单号: {}, 本地: {}, 通知: {}",
                        orderNo, order.getAmount(), notifyAmount);
                return "failure";
            }
        } catch (NumberFormatException e) {
            log.error("支付宝通知金额格式错误，订单号: {}", orderNo, e);
            return "failure";
        }

        // 3. 幂等流转（WHERE status=0）
        boolean changed = orderService.markPaidByAlipay(orderNo, tradeNo);
        log.info("支付宝异步通知处理完成，订单号: {}, 状态流转: {}", orderNo, changed);
        // 必须返回 "success"（纯文本，不是 JSON），否则支付宝会持续重试
        return "success";
    }

    /** 校验订单归属：只能操作自己的订单 */
    private Orders requireOwnOrder(String orderNo, HttpServletRequest request) {
        Orders order = orderService.getByOrderNo(orderNo);
        if (order == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        Long userId = (Long) request.getSession().getAttribute("userId");
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        return order;
    }
}
