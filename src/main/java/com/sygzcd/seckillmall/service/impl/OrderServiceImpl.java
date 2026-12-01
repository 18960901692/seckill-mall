package com.sygzcd.seckillmall.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.PayResultDTO;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.entity.Orders;
import com.sygzcd.seckillmall.entity.Product;
import com.sygzcd.seckillmall.mapper.OrdersMapper;
import com.sygzcd.seckillmall.mapper.ProductMapper;
import com.sygzcd.seckillmall.service.OrderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 订单服务实现
 * 职责：订单查询、订单取消（状态流转+释放库存）、订单支付（状态流转）
 */
@Slf4j
@Service
public class OrderServiceImpl implements OrderService {

    @Autowired
    private OrdersMapper ordersMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private static final String USER_SECKILL_KEY = "seckill:user:";

    @Override
    public Orders getByOrderNo(String orderNo) {
        return ordersMapper.selectOne(
                new LambdaQueryWrapper<Orders>().eq(Orders::getOrderNo, orderNo)
        );
    }

    /**
     * 取消订单（订单状态流转 + 释放库存）
     * 1. 事务内：取消订单状态流转（UPDATE status=2 WHERE status=0）+ 回滚 MySQL 库存
     * 2. 事务外：失效商品缓存 + 删除用户抢购记录
     *
     * Redis 库存为什么不在此 INCR（H-4）：
     * 秒杀预扣与对账校正都在 seckill:lock:{pid} 分布式锁内串行执行，若取消路径无锁 INCR，
     * 会与 StockReconcileService 的"读 Redis→判定不一致→SET 校正"交错，造成 Redis 虚高
     * （INCR 落在 SET 之后），60s 内可能多放一个请求进 DB。正向库存校正统一收敛到对账任务
     * 单一职责：取消后 Redis 短暂少 1（保守方向，只可能少卖），由 StockReconcileService
     * 每 60s 以 MySQL 为准 SET 校正恢复，彻底消除无锁写者破坏锁不变量。
     */
    @Override
    public void cancelOrder(String orderNo) {
        Orders order = getByOrderNo(orderNo);
        if (order == null || order.getStatus() != 0) {
            return;
        }

        Long productId = order.getProductId();
        Long userId = order.getUserId();
        boolean[] cancelled = {false};

        // 编程式事务：只包含 DB 操作，事务提交后才执行 Redis/缓存操作
        transactionTemplate.execute(status -> {
            // 订单取消状态流转：条件更新 WHERE status=0 保证支付与取消竞争时只有一个成功
            int d = ordersMapper.cancelOrderById(order.getId());
            if (d == 0) {
                log.info("订单已被其他请求处理（支付或取消），跳过，订单号: {}", orderNo);
                return null;
            }

            // 回滚 MySQL 库存（原子操作）+ 同步递增版本号
            productMapper.update(null,
                    new UpdateWrapper<Product>()
                            .eq("id", productId)
                            .setSql("stock = stock + 1, version = version + 1")
            );

            cancelled[0] = true;
            return null;
        });

        // 事务提交后执行以下操作（若事务回滚则不会执行）
        if (cancelled[0]) {
            // 注意：取消订单不再自行 INCR Redis 库存，正向库存校正已收敛到 StockReconcileService——
            // 它持 seckill:lock:{pid} 与秒杀/对账的 Redis 操作串行，锁内重查 MySQL 后以最新值 SET，
            // 是唯一可信的正向校正写者。
            // 如果取消自行 INCR，要么需要也持这把锁（引入额外锁竞争，但取消是低频操作不值得），
            // 要么无锁写（理论上只导致 Redis 短暂偏高、后续对账 SET 回，但不值得为低频场景复杂化）。
            // 代价：60s 内 Redis 短暂少 1（保守方向，只可能少卖、不可能超卖），对账自动恢复。

            // 注意：此处不再失效商品缓存。ProductDTO 不含 stock/version，取消改的仅是这两个字段，
            // 与 DTO 里的 name/price/hot/createTime 无关，失效后重建出来逐字段一模一样。库存独立维护。

            // 删除用户抢购记录，允许重新抢购
            String userKey = USER_SECKILL_KEY + productId + ":" + userId;
            stringRedisTemplate.delete(userKey);

            log.info("订单取消成功（状态流转），订单号: {}, 商品ID: {}, 用户ID: {}", orderNo, productId, userId);
        }
    }

    /**
     * 支付订单（订单状态流转：status=0 → status=1）
     * 数据库条件更新 WHERE status=0 保证支付幂等：
     * - 重复支付只有一次成功
     * - 与超时取消竞争时，只有一个状态流转成功
     */
    @Override
    public PayResultDTO payOrder(String orderNo, Long userId) {
        // 1. 查询订单
        Orders order = getByOrderNo(orderNo);
        if (order == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }

        // 2. 用户归属校验（防止支付他人订单）
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }

        // 3. 状态校验（给用户友好的错误提示）
        if (order.getStatus() != 0) {
            throw new BusinessException(ResultCode.ORDER_ALREADY_HANDLED);
        }

        // 4. 生成支付流水号（UUID 保证全局唯一）
        String transactionId = UUID.randomUUID().toString().replace("-", "");

        // 5. 数据库条件更新实现支付幂等
        //    两个并发支付请求只有一个能更新成功
        int affected = ordersMapper.payOrder(orderNo, userId, transactionId);
        if (affected == 0) {
            throw new BusinessException(ResultCode.ORDER_STATUS_CHANGED);
        }

        // 6. 返回支付结果
        PayResultDTO result = new PayResultDTO();
        result.setOrderNo(orderNo);
        result.setStatus(1);
        result.setPayTime(LocalDateTime.now());

        log.info("订单支付成功，订单号: {}, 用户ID: {}, 流水号: {}", orderNo, userId, transactionId);
        return result;
    }

    /**
     * 支付宝支付成功后的状态流转（系统侧调用，无用户 Session）
     * 与 payOrder 的区别：不校验用户归属（异步回调没有登录态），但仍靠 WHERE status=0 幂等。
     * 该方法可能被调用多次（回调重试 + 主动轮询），重复调用返回 false 而不是抛异常。
     */
    @Override
    public boolean markPaidByAlipay(String orderNo, String alipayTradeNo) {
        Orders order = getByOrderNo(orderNo);
        if (order == null) {
            log.warn("支付宝回调订单不存在，订单号: {}", orderNo);
            return false;
        }
        if (order.getStatus() != 0) {
            // 已支付/已取消：幂等返回，不重复流转
            log.info("支付宝回调订单已处理，跳过，订单号: {}, 当前状态: {}", orderNo, order.getStatus());
            return false;
        }

        // 用支付宝交易号作为流水号，便于与支付宝对账
        int affected = ordersMapper.payOrderByAlipay(orderNo, alipayTradeNo);
        if (affected > 0) {
            log.info("支付宝支付成功，订单状态流转完成，订单号: {}, 支付宝交易号: {}", orderNo, alipayTradeNo);
            return true;
        }
        // 并发场景：另一请求（回调 or 轮询 or 超时取消）先完成了流转
        log.info("支付宝回调竞争失败（已被其他请求处理），订单号: {}", orderNo);
        return false;
    }

    @Override
    public List<Orders> getUserOrders(Long userId, int page, int size) {
        Page<Orders> pageObj = new Page<>(page, size);
        Page<Orders> result = ordersMapper.selectPage(
                pageObj,
                new LambdaQueryWrapper<Orders>()
                        .eq(Orders::getUserId, userId)
                        .orderByDesc(Orders::getCreateTime)
        );
        return result.getRecords();
    }
}