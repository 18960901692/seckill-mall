package com.sygzcd.seckillmall.service;

import com.sygzcd.seckillmall.common.PayResultDTO;
import com.sygzcd.seckillmall.entity.Orders;

import java.util.List;

/**
 * 订单服务接口
 * 职责：订单CRUD、取消订单、支付订单、查询订单
 */
public interface OrderService {
    
    /**
     * 根据订单号查询订单
     */
    Orders getByOrderNo(String orderNo);
    
    /**
     * 取消订单（超时未支付，释放库存）
     * 数据库条件更新 WHERE status=0 保证并发安全
     */
    void cancelOrder(String orderNo);
    
    /**
     * 支付订单（将未支付订单变更为已支付状态）
     * 数据库条件更新 WHERE status=0 保证支付幂等
     */
    PayResultDTO payOrder(String orderNo, Long userId);

    /**
     * 支付宝支付成功后的状态流转（系统侧调用，无用户 Session）
     * 用 DB 条件更新 WHERE status=0 保证幂等；支付宝交易号写入 transaction_id 用于对账
     *
     * @return true=本次流转成功；false=订单已处理或不存在（幂等，不抛异常）
     */
    boolean markPaidByAlipay(String orderNo, String alipayTradeNo);

    /**
     * 查询用户订单列表（分页）
     */
    List<Orders> getUserOrders(Long userId, int page, int size);
}