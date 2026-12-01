package com.sygzcd.seckillmall.service;

import com.sygzcd.seckillmall.common.ProductDTO;

import java.util.List;
import java.util.Map;

public interface ProductService {

    /**
     * 根据ID查询商品
     * 返回 ProductDTO（不含 stock、version），库存通过 getStock() 单独查询
     * Caffeine 缓存存 ProductDTO，Redis 存完整 Product
     */
    ProductDTO getById(Long id);

    /**
     * 查询商品列表（供前端首页展示）
     * 基本信息直接查 DB，库存走 getStock() 读 Redis 实时值
     * 不复用 getById 的三级缓存：列表是全量扫描，走布隆会漏掉未预热的新商品
     */
    List<Map<String, Object>> listProducts();
    
    /**
     * 查询商品库存（三级缓存）
     */
    Integer getStock(Long id);
    
    /**
     * 预热商品到缓存
     */
    void warmUpProduct(Long id);
    
    /**
     * 失效商品缓存（Caffeine + Redis + 广播通知其他实例）
     */
    void invalidateCache(Long id);
}
