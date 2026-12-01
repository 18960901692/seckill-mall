package com.sygzcd.seckillmall.common;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 支付宝预下单结果：qr_code 码串交给前端渲染二维码
 */
@Data
public class PrepayResultDTO {
    /** 本地商户订单号（与 orders.order_no 一致） */
    private String orderNo;
    /** 支付宝返回的二维码码串（https://qr.alipay.com/...） */
    private String qrCode;
    /** 付款金额 */
    private BigDecimal amount;
}
