package com.sygzcd.seckillmall.controller;

import com.sygzcd.seckillmall.annotation.RequireAdmin;
import com.sygzcd.seckillmall.common.BusinessException;
import com.sygzcd.seckillmall.common.ProductDTO;
import com.sygzcd.seckillmall.common.Result;
import com.sygzcd.seckillmall.common.ResultCode;
import com.sygzcd.seckillmall.service.ProductService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "商品模块", description = "商品查询接口")
@RestController
@RequestMapping("/api/product")
public class ProductController {

    @Autowired
    private ProductService productService;

    @Operation(summary = "查询商品列表", description = "返回全部商品及 Redis 实时库存，供前端首页展示")
    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list() {
        return Result.success(productService.listProducts());
    }

    @Operation(summary = "查询商品详情")
    @GetMapping("/{id}")
    public Result<ProductDTO> getById(@PathVariable Long id) {
        ProductDTO product = productService.getById(id);
        if (product == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        return Result.success(product);
    }

    @Operation(summary = "查询商品库存")
    @GetMapping("/{id}/stock")
    public Result<Integer> getStock(@PathVariable Long id) {
        Integer stock = productService.getStock(id);
        return Result.success(stock);
    }

    @RequireAdmin
    @Operation(summary = "预热商品到缓存（管理员）")
    @PostMapping("/{id}/warmup")
    public Result<Void> warmUp(@PathVariable Long id) {
        productService.warmUpProduct(id);
        return Result.success();
    }
}
