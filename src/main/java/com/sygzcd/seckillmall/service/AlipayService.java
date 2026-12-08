package com.sygzcd.seckillmall.service;

import com.alipay.api.AlipayClient;
import com.alipay.api.request.AlipayTradePrecreateRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.response.AlipayTradePrecreateResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.internal.util.AlipaySignature;
import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.PayQueryResultDTO;
import com.sygzcd.seckillmall.common.PrepayResultDTO;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.config.AlipayConfig;
import com.sygzcd.seckillmall.entity.Orders;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * 支付宝沙箱支付服务（当面付：precreate 扫码 + query 轮询）
 *
 * 流程：
 * 1. 前端点击支付 → precreate(orderNo) → 拿 qr_code 码串 → 前端渲染二维码
 * 2. 用户用沙箱版支付宝扫码支付（虚拟余额，密码 111111）
 * 3. 前端每 5 秒调 query(orderNo) → 查到 TRADE_SUCCESS 后流转本地订单状态
 * 4. 若配置了 notify_url，支付宝也会异步回调（需验签），两条路都收敛到 OrderService.markPaidByAlipay
 *
 * 注意：本地开发支付宝服务器无法访问 localhost，所以以 query 轮询为主，
 * notify_url 留空但回调接口保留，部署到公网后配置即用。
 */
@Slf4j
@Service
public class AlipayService {

    @Autowired
    private AlipayClient alipayClient;

    @Autowired
    private AlipayConfig alipayConfig;

    @Autowired
    private OrderService orderService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 沙箱交易状态：等待付款 */
    private static final String WAIT_BUYER_PAY = "WAIT_BUYER_PAY";
    /** 沙箱交易状态：支付成功 */
    private static final String TRADE_SUCCESS = "TRADE_SUCCESS";
    /** 沙箱交易状态：交易关闭（超时/撤销） */
    private static final String TRADE_CLOSED = "TRADE_CLOSED";

    /**
     * 预下单：调用 alipay.trade.precreate 生成二维码码串
     *
     * @param order 本地订单（已做归属校验）
     * @return 二维码码串 + 金额
     */
    public PrepayResultDTO precreate(Orders order) {
        checkConfigured();

        try {
            AlipayTradePrecreateRequest request = new AlipayTradePrecreateRequest();

            // biz_content：out_trade_no 用本地订单号，total_amount 用订单金额
            Map<String, Object> biz = new HashMap<>();
            biz.put("out_trade_no", order.getOrderNo());
            biz.put("total_amount", formatAmount(order.getAmount()));
            biz.put("subject", "秒杀商城订单-" + order.getOrderNo());
            // 相对超时 15 分钟（沙箱上限 15 小时）
            biz.put("timeout_express", "15m");
            request.setBizContent(objectMapper.writeValueAsString(biz));

            // 配置了公网 notify_url 才设置；本地开发留空，走 query 轮询
            String notifyUrl = alipayConfig.getNotifyUrl();
            if (notifyUrl != null && !notifyUrl.isBlank()) {
                request.setNotifyUrl(notifyUrl);
            }

            // 证书模式必须调用 certificateExecute()，用 execute() 会被 SDK 拒绝
            AlipayTradePrecreateResponse response = alipayClient.certificateExecute(request);
            if (!response.isSuccess()) {
                log.error("支付宝预下单失败，订单号: {}, code: {}, subCode: {}, subMsg: {}",
                        order.getOrderNo(), response.getCode(), response.getSubCode(), response.getSubMsg());
                throw new BusinessException(ResultCode.PAY_ERROR,
                        "支付宝预下单失败：" + (response.getSubMsg() != null ? response.getSubMsg() : response.getMsg()));
            }

            log.info("支付宝预下单成功，订单号: {}, qr_code: {}", order.getOrderNo(), response.getQrCode());
            PrepayResultDTO result = new PrepayResultDTO();
            result.setOrderNo(order.getOrderNo());
            result.setQrCode(response.getQrCode());
            result.setAmount(order.getAmount());
            return result;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("支付宝预下单异常，订单号: {}", order.getOrderNo(), e);
            throw new BusinessException(ResultCode.PAY_ERROR, "支付宝预下单异常：" + e.getMessage());
        }
    }

    /**
     * 主动查单：调用 alipay.trade.query，支付成功则流转本地订单状态
     *
     * 幂等：重复查询、或已支付后再查，markPaidByAlipay 靠 WHERE status=0 只流转一次
     */
    public PayQueryResultDTO query(String orderNo) {
        checkConfigured();

        try {
            AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
            Map<String, Object> biz = new HashMap<>();
            biz.put("out_trade_no", orderNo);
            request.setBizContent(objectMapper.writeValueAsString(biz));

            // 证书模式必须调用 certificateExecute()
            AlipayTradeQueryResponse response = alipayClient.certificateExecute(request);
            String status = response.getTradeStatus();

            PayQueryResultDTO result = new PayQueryResultDTO();
            result.setOrderNo(orderNo);
            result.setTradeStatus(status == null ? "UNKNOWN" : status);

            // 支付宝返回 TRADE_SUCCESS 或 TRADE_FINISHED 都算成功
            boolean success = response.isSuccess()
                    && (TRADE_SUCCESS.equals(status) || "TRADE_FINISHED".equals(status));
            if (success) {
                // 交易成功 → 流转本地订单（幂等）
                orderService.markPaidByAlipay(orderNo, response.getTradeNo());
                result.setPaid(true);
            } else {
                result.setPaid(false);
                // 扫码前支付宝尚未创建交易，query 会返回 40004/ACQ.TRADE_NOT_EXIST，属轮询预期行为，仅 debug 级别记录
                boolean tradeNotExist = "40004".equals(response.getCode())
                        && "ACQ.TRADE_NOT_EXIST".equals(response.getSubCode());
                if (tradeNotExist || WAIT_BUYER_PAY.equals(status) || TRADE_CLOSED.equals(status)) {
                    log.debug("支付宝查单未支付，订单号: {}, code: {}, subCode: {}",
                            orderNo, response.getCode(), response.getSubCode());
                } else {
                    log.warn("支付宝查单返回异常，订单号: {}, code: {}, subCode: {}, subMsg: {}",
                            orderNo, response.getCode(), response.getSubCode(), response.getSubMsg());
                }
            }
            return result;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("支付宝查单异常，订单号: {}", orderNo, e);
            throw new BusinessException(ResultCode.PAY_ERROR, "支付宝查单异常：" + e.getMessage());
        }
    }

    /**
     * 异步通知验签（生产环境必做，防止伪造回调）
     *
     * @param params 支付宝 POST 过来的全部参数（含 sign / sign_type）
     * @return 验签是否通过
     */
    public boolean verifyNotify(Map<String, String> params) {
        if (!isConfigured()) {
            return false;
        }
        try {
            // 验签时必须剔除 sign 和 sign_type 两个字段
            Map<String, String> signed = new HashMap<>(params);
            signed.remove("sign");
            signed.remove("sign_type");
            String alipayPublicKey = alipayConfig.getAlipayPublicKeyFromCert();
            if (alipayPublicKey == null) {
                log.error("支付宝公钥证书读取失败，无法验签异步通知");
                return false;
            }
            return AlipaySignature.rsaCheckV1(
                    signed,
                    alipayPublicKey,
                    "UTF-8",
                    "RSA2"
            );
        } catch (Exception e) {
            log.error("支付宝异步通知验签异常", e);
            return false;
        }
    }

    /** 密钥未配置时给出明确提示，避免 SDK 底层异常让人摸不着头脑 */
    private void checkConfigured() {
        if (!alipayConfig.isConfigured()) {
            // 证书模式：appId / 私钥必须配；三份证书默认在 certs/ 下（路径有默认值，也可用环境变量覆盖）。
            // 旧文案误写成 ALIPAY_PUBLIC_KEY，实际 yaml 里没有这个变量，照着配永远不生效。
            throw new BusinessException(ResultCode.PAY_ERROR,
                    "支付宝沙箱未配置：请在 .env 配置 ALIPAY_APP_ID / ALIPAY_PRIVATE_KEY，"
                            + "并把三份证书放到 certs/ 目录（或用 ALIPAY_APP_CERT_PATH / "
                            + "ALIPAY_ALIPAY_PUBLIC_CERT_PATH / ALIPAY_ROOT_CERT_PATH 指定路径）");
        }
    }

    /** DECIMAL(10,2) 转字符串，保留两位小数 */
    private String formatAmount(BigDecimal amount) {
        return amount.setScale(2, BigDecimal.ROUND_HALF_UP).toPlainString();
    }

    /** 供 Controller 判断配置状态 */
    public boolean isConfigured() {
        return alipayConfig.isConfigured();
    }
}
