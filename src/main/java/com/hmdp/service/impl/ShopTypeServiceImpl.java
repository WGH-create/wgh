package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.json.JSONUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.ShopType;
import com.hmdp.mapper.ShopTypeMapper;
import com.hmdp.service.IShopTypeService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisConstants;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class ShopTypeServiceImpl extends ServiceImpl<ShopTypeMapper, ShopType> implements IShopTypeService {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Override
    public Result queryList() {
     String key = RedisConstants.CACHE_SHOPTYPE_KEY;
     List<String> list = stringRedisTemplate.opsForList().range(key,0,-1);
     List<ShopType> typeList = new ArrayList<>();
     if(CollectionUtil.isNotEmpty(list)){
         for(String s : list){
             ShopType shopType = JSONUtil.toBean(s,ShopType.class);
             typeList.add(shopType);
         }
         return Result.ok(typeList);
     }
     typeList = query().orderByAsc("sort").list();
     if(CollectionUtil.isEmpty(typeList)){
         return Result.fail("店铺类型不存在");
     }
     for(ShopType shopType : typeList){
         String s = JSONUtil.toJsonStr(shopType);
         list.add(s);
     }
    stringRedisTemplate.opsForList().rightPushAll(key,list);
     stringRedisTemplate.expire(key,RedisConstants.CACHE_SHOPTYPE_TTL, TimeUnit.MINUTES);

        return Result.ok(typeList);
    }

}
