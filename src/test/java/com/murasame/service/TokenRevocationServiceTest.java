package com.murasame.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TokenRevocationServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private TokenRevocationService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new TokenRevocationService();
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redisTemplate);
    }

    @Test
    void revokeAllBefore_writesCutoffWithTtl() {
        service.revokeAllBefore(7L);
        verify(valueOperations).set(eq("auth:revoked-before:7"), anyString(), any(Duration.class));
    }

    @Test
    void isRevoked_trueWhenIssuedBeforeCutoff() {
        when(valueOperations.get("auth:revoked-before:7")).thenReturn("2000000000");
        Date old = new Date(1_000_000_000_000L);
        assertTrue(service.isRevoked(7L, old));
    }

    @Test
    void isRevoked_falseWhenIssuedAfterCutoff() {
        when(valueOperations.get("auth:revoked-before:7")).thenReturn("1000");
        Date recent = new Date(2_000_000_000_000L);
        assertFalse(service.isRevoked(7L, recent));
    }

    @Test
    void isRevoked_failOpenWhenRedisThrows() {
        when(valueOperations.get(anyString())).thenThrow(new RuntimeException("redis down"));
        assertFalse(service.isRevoked(7L, new Date()));
    }
}