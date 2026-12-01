package com.sygzcd.seckillmall.common;

import lombok.Data;

/**
 * 支付宝查单结果：前端据此判断是否跳转
 */
@Data
public class PayQueryResultDTO {
    private String orderNo;
    /** 是否已支付（TRADE_SUCCESS / TRADE_FINISHED） */
    private boolean paid;
    /** 支付宝原始交易状态：WAIT_BUYER_PAY / TRADE_SUCCESS / TRADE_CLOSED 等 */
    private String tradeStatus;
}
