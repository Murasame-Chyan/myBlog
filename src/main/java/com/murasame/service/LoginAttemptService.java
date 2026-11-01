package com.murasame.service;

import com.murasame.util.EmailUtil;
import jakarta.annotation.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 登录失败锁定：5 次失败后锁定 5 分钟（按规范化后的邮箱计数，防大小写变体绕过）。
 * Redis 异常时 fail-open（只告警，不阻断登录），避免缓存故障导致全站无法登录。
 */
@Service
public class LoginAttemptService {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);
    private static final String PREFIX = "login:attempts:";
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration LOCK_DURATION = Duration.ofMinutes(5);

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    public String checkLocked(String email) {
        String normalized = EmailUtil.normalize(email);
        if (normalized == null) {
            return null;
        }
        try {
            String key = PREFIX + normalized;
            String countStr = stringRedisTemplate.opsForValue().get(key);
            if (countStr == null) {
                return null;
            }
            int count;
            try {
                count = Integer.parseInt(countStr);
            } catch (NumberFormatException e) {
                return null;
            }
            if (count < MAX_ATTEMPTS) {
                return null;
            }
            Long remainingSeconds = stringRedisTemplate.getExpire(key, TimeUnit.SECONDS);
            long remainingMinutes = remainingSeconds != null && remainingSeconds > 0
                    ? (long) Math.ceil(remainingSeconds / 60.0)
                    : 5;
            return "账号已被锁定，请 " + remainingMinutes + " 分钟后再试";
        } catch (Exception e) {
            log.warn("Login attempt check skipped (Redis may be unavailable): {}", e.getMessage());
            return null;
        }
    }

    public void recordFailedAttempt(String email) {
        String normalized = EmailUtil.normalize(email);
        if (normalized == null) {
            return;
        }
        try {
            Long count = stringRedisTemplate.opsForValue().increment(PREFIX + normalized);
            if (count != null && count == 1) {
                stringRedisTemplate.expire(PREFIX + normalized, LOCK_DURATION);
            }
        } catch (Exception e) {
            log.warn("Failed to record login attempt (Redis may be unavailable): {}", e.getMessage());
        }
    }

    public void resetAttempts(String email) {
        String normalized = EmailUtil.normalize(email);
        if (normalized == null) {
            return;
        }
        try {
            stringRedisTemplate.delete(PREFIX + normalized);
        } catch (Exception e) {
            log.warn("Failed to reset login attempts (Redis may be unavailable): {}", e.getMessage());
        }
    }
}