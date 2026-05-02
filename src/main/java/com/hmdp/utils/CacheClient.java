package com.hmdp.utils;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.events.Event;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;

@Component
@Slf4j
public class CacheClient {
    /**
     * 缓存工具封装
     */
    private final StringRedisTemplate stringRedisTemplate;

    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public void set(String key, Object value, Long time, TimeUnit unit){
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value),time,unit);
    }
    public void setWithLogicalExpire(String key, Object value, Long time, TimeUnit unit){
        //设置逻辑过期
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }
    public void setWithThrough(String key, Object value, Long time, TimeUnit unit){
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value),time,unit);
    }

    /**
     * 缓存穿透
     * @param keyPrefix
     * @param id
     * @param type
     * @param dbFallback
     * @param time
     * @param unit
     * @return
     * @param <R>
     * @param <ID>
     */
    public <R,ID> R queryWithPassThrough(
            String keyPrefix, ID id, Class<R> type, Function<ID,R> dbFallback, Long time, TimeUnit unit){
        //1.从Redis查询商铺缓存
        String key = keyPrefix + id;
        String json = stringRedisTemplate.opsForValue().get(key);
        //2.判断是否存在，存在直接返回
        if(StrUtil.isNotBlank(json)){
            return JSONUtil.toBean(json, type);
        }
        //判断命中是否为空值
        if("".equals(json)){
            return null;
        }
        //3.不存在，根据id查询数据库
        R r = dbFallback.apply(id);

        //4.数据库中也不存在，返回错误
        if(r == null){
            stringRedisTemplate.opsForValue().set(key,"",RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);

            return null;
        }

        //5.存在，缓存到Redis
       this.set(key,r,time,unit);

        //6.返回
        return r;
    }


    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    /**
     * 逻辑过期解决缓存击穿
     * @param keyPrefix
     * @param id
     * @param type
     * @param dbFallback
     * @param time
     * @param unit
     * @return
     * @param <R>
     * @param <ID>
     */
    public <R,ID> R queryWithLogicalExpire(
            String keyPrefix,ID id,Class<R> type,Function<ID,R> dbFallback,Long time, TimeUnit unit){
        //1.从Redis查询商铺缓存
        String key = keyPrefix + id;
        String json = stringRedisTemplate.opsForValue().get(key);
        //2.判断是否存在，存在直接返回
        if(StrUtil.isBlank(json)){
            //不存在
            return null;
        }
        //命中,先把json序列化为对象
        RedisData redisData = JSONUtil.toBean(json, RedisData.class);
        R r = JSONUtil.toBean((JSONObject) redisData.getData(),type);
        LocalDateTime expireTime = redisData.getExpireTime();
        //判断是否过期
        if(expireTime.isAfter(LocalDateTime.now())){
            //未过期，返回
            return r;
        }
        //过期
        //重建缓存
        //获取锁
        String lockKey = RedisConstants.LOCK_SHOP_KEY +id;
        Boolean isLock = tryLock(lockKey);
        //判断是否获取锁成功
        if(isLock){
            //成功,开启独立线程，重建缓存
            CACHE_REBUILD_EXECUTOR.submit(() ->{
                try {
                   //查询数据库
                    R r1 = dbFallback.apply(id);
                    //写入redis
                    this.setWithLogicalExpire(key,r,time,unit);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }finally {
                    unLock(lockKey);
                }
            });
        }
        //6.不成功，返回过期数据
        return r;
    }

    /**
     * 互斥锁解决缓存击穿
     * @param keyPrefix
     * @param id
     * @param type
     * @param dbFallback
     * @param time
     * @param unit
     * @return
     * @param <R>
     * @param <ID>
     */
     public <R,ID> R queryWithThrough(
             String keyPrefix,ID id,Class<R> type,Function<ID,R> dbFallback,Long time, TimeUnit unit){
       //1.从Redis查询商铺缓存
       String key = keyPrefix + id;
       String json = stringRedisTemplate.opsForValue().get(key);
       //2.判断是否存在，存在直接返回
       if(StrUtil.isNotBlank(json)){
           return JSONUtil.toBean(json, type);

       }
       if("".equals(json)){
           return null;
       }
       //获取互斥锁
       String lockKey = "lock:shop:" + id;
       R r = null;
       try {
           Boolean isLock = tryLock(lockKey);
           //获取不成功
           if(!isLock){
               //休眠
               Thread.sleep(50);
               return queryWithThrough(keyPrefix,id,type,dbFallback,time,unit);
           }
           //3.成功，根据id查询数据库
            r = dbFallback.apply(id);

           //4.数据库中也不存在，返回错误
           if(r == null){
               stringRedisTemplate.opsForValue().set(key,"",RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);

               return null;
           }

           //5.存在，缓存到Redis
          this.setWithThrough(key,r,time,unit);
       } catch (InterruptedException e) {
           throw new RuntimeException(e);
       }finally {
           //释放锁
           unLock(lockKey);
       }

       //6.返回
       return r;
   }
    public Boolean tryLock(String key){
        Boolean lock = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", 10, TimeUnit.SECONDS);
        return BooleanUtil.isTrue(lock);
    }

    public void unLock(String key){
        stringRedisTemplate.delete(key);
    }
}
