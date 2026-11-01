package com.murasame.service;

import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Date;

/**
 * 用户级 token 吊销：记录"该用户在此时间点之前签发的 token 全部作废"。
 * 用于密码重置等场景，避免旧 access/refresh 在有效期内继续可用。
 * 存 Redis（TTL 覆盖 refresh 有效期 + 缓冲）；Redis 不可用时 fail-open（保留可用性），仅告警。
 */
@Service
public class TokenRevocationService {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationService.class);
    private static final String PREFIX = "auth:revoked-before:";
    private static final Duration TTL = Duration.ofDays(8);

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** 吊销该用户当前已签发的全部 token（此后签发的不受影响） */
    public void revokeAllBefore(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            long nowSeconds = System.currentTimeMillis() / 1000L;
            stringRedisTemplate.opsForValue().set(PREFIX + userId, String.valueOf(nowSeconds), TTL);
        } catch (Exception e) {
            log.warn("Failed to record token revocation for userId={} (Redis may be unavailable): {}", userId, e.getMessage());
        }
    }

    /** 判断某签发时间的 token 是否已被吊销；异常时 fail-open（视为未吊销） */
    public boolean isRevoked(Long userId, Date issuedAt) {
        if (userId == null || issuedAt == null) {
            return false;
        }
        try {
            String value = stringRedisTemplate.opsForValue().get(PREFIX + userId);
            if (value == null) {
                return false;
            }
            long revokedBefore = Long.parseLong(value);
            return issuedAt.getTime() / 1000L < revokedBefore;
        } catch (Exception e) {
            log.warn("Token revocation check failed for userId={} (fail-open): {}", userId, e.getMessage());
            return false;
        }
    }
}