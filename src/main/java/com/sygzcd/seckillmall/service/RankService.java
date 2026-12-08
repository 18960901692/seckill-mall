package com.sygzcd.seckillmall.service;

import java.util.List;
import java.util.Map;

public interface RankService {

    /** 积分 ZSet key：答题 Lua 脚本与 RankServiceImpl 共用，避免两处硬编码不一致 */
    String RANK_KEY = "rank:score";

    /**
     * 添加积分
     */
    void addScore(Long userId, double score);
    
    /**
     * 获取用户积分
     */
    Double getUserScore(Long userId);
    
    /**
     * 获取 Top N 排行榜
     */
    List<Map<String, Object>> getTopN(int n);
    
    /**
     * 获取用户排名
     */
    Long getUserRank(Long userId);
}
