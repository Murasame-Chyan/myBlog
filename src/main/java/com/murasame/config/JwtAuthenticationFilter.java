package com.murasame.config;

import com.murasame.entity.Users;
import com.murasame.service.PermissionService;
import com.murasame.service.TokenRevocationService;
import com.murasame.service.UserService;
import com.murasame.util.CookieUtil;
import com.murasame.util.JwtUtil;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Date;

public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);
    private static final String ACCESS_TOKEN_COOKIE = "access_token";
    private static final String REFRESH_TOKEN_COOKIE = "refresh_token";

    private final JwtUtil jwtUtil;
    private final StringRedisTemplate redisTemplate;
    private final UserService userService;
    private final CookieUtil cookieUtil;
    private final JwtProperties jwtProperties;
    private final PermissionService permissionService;
    private final TokenRevocationService tokenRevocationService;
    /** true=Redis 故障时放行（fail-open，保可用）；false=拒绝（fail-closed，保安全） */
    private final boolean redisFailOpen;

    public JwtAuthenticationFilter(JwtUtil jwtUtil, StringRedisTemplate redisTemplate,
                                   UserService userService, CookieUtil cookieUtil,
                                   JwtProperties jwtProperties, PermissionService permissionService,
                                   TokenRevocationService tokenRevocationService,
                                   String redisFailureMode) {
        this.jwtUtil = jwtUtil;
        this.redisTemplate = redisTemplate;
        this.userService = userService;
        this.cookieUtil = cookieUtil;
        this.jwtProperties = jwtProperties;
        this.permissionService = permissionService;
        this.tokenRevocationService = tokenRevocationService;
        this.redisFailOpen = !"closed".equalsIgnoreCase(redisFailureMode);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = extractFromHeader(request);
        if (token == null) {
            token = extractFromCookie(request);
        }

        if (token != null && jwtUtil.isValidToken(token) && jwtUtil.isAccessToken(token)) {
            String jti = jwtUtil.getJti(token);
            if (jti != null && isBlacklisted(jti)) {
                log.debug("Token jti={} is blacklisted", jti);
                filterChain.doFilter(request, response);
                return;
            }

            Claims claims = jwtUtil.parseToken(token);
            Long userId = null;
            Object uid = claims.get("userId");
            if (uid instanceof Number) {
                userId = ((Number) uid).longValue();
            }
            Users user = userId != null ? userService.getUserById(userId) : null;
            Date issuedAt = claims.getIssuedAt();

            // 封禁/已吊销 token 不再认证
            if (user != null && isDisabled(user)) {
                log.debug("JWT user disabled: userId={}", userId);
                user = null;
            }
            if (user != null && tokenRevocationService.isRevoked(user.getId(), issuedAt)) {
                log.debug("JWT revoked by user-level cutoff: userId={}", userId);
                user = null;
            }

            if (user != null) {
                request.setAttribute("currentUser", user);
                UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                        user, null,
                        permissionService.getUserPermissionCodes(user.getId())
                                .stream()
                                .map(SimpleGrantedAuthority::new)
                                .toList());
                SecurityContextHolder.getContext().setAuthentication(auth);
                log.debug("JWT authenticated: userId={}", user.getId());
            }
        }

        // 透明续期：access_token 无效但 refresh_token 有效时，自动签发新 token 对
        if (request.getAttribute("currentUser") == null) {
            trySilentRefresh(request, response);
        }

        filterChain.doFilter(request, response);
    }

    private boolean isDisabled(Users user) {
        return user.getStatus() != null && user.getStatus() == 1;
    }

    /** Redis 黑名单检查：异常时按配置 fail-open / fail-closed */
    private boolean isBlacklisted(String jti) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey("jwt:blacklist:" + jti));
        } catch (Exception e) {
            if (redisFailOpen) {
                log.warn("Blacklist check skipped (Redis unavailable, fail-open): {}", e.getMessage());
                return false;
            }
            log.error("Blacklist check failed (Redis unavailable, fail-closed): {}", e.getMessage());
            return true;
        }
    }

    // 尝试用 refresh_token 静默续期，成功则设置 currentUser 和 SecurityContext
    private void trySilentRefresh(HttpServletRequest request, HttpServletResponse response) {
        String refreshToken = extractRefreshTokenFromCookie(request);
        if (refreshToken == null || !jwtUtil.isValidToken(refreshToken) || !jwtUtil.isRefreshToken(refreshToken)) {
            return;
        }

        String rtJti = jwtUtil.getJti(refreshToken);
        if (rtJti == null) {
            return;
        }
        Date refreshIssuedAt = jwtUtil.getIssuedAt(refreshToken);

        Long userId = null;
        try {
            if (isBlacklisted(rtJti)) {
                String cached = redisTemplate.opsForValue().get("jwt:refresh-result:" + rtJti);
                if (cached != null) {
                    try {
                        userId = Long.parseLong(cached);
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else {
                userId = jwtUtil.getUserIdFromToken(refreshToken);
                if (userId != null) {
                    Users checkUser = userService.getUserById(userId);
                    if (checkUser == null || isDisabled(checkUser)
                            || tokenRevocationService.isRevoked(userId, refreshIssuedAt)) {
                        clearAuthCookies(response);
                        return;
                    }
                    redisTemplate.opsForValue().set(
                            "jwt:refresh-result:" + rtJti,
                            userId.toString(),
                            Duration.ofSeconds(30));
                    long remaining = jwtUtil.getRemainingMillis(refreshToken);
                    if (remaining > 0) {
                        redisTemplate.opsForValue().set(
                                "jwt:blacklist:" + rtJti, "1",
                                Duration.ofMillis(remaining));
                    }
                    String newAT = jwtUtil.generateAccessToken(checkUser.getId(), checkUser.getEmail(), checkUser.getNickname());
                    String newRT = jwtUtil.generateRefreshToken(checkUser.getId());
                    cookieUtil.writeAccessToken(response, newAT, (int) (jwtProperties.getAccessTokenExpiration() / 1000));
                    cookieUtil.writeRefreshToken(response, newRT, (int) (jwtProperties.getRefreshTokenExpiration() / 1000));
                    log.debug("JWT silent refresh: userId={}", checkUser.getId());
                }
            }
        } catch (Exception e) {
            log.warn("Silent refresh failed (Redis may be unavailable): {}", e.getMessage());
            return;
        }

        if (userId != null) {
            try {
                Users user = userService.getUserById(userId);
                if (user != null && !isDisabled(user)
                        && !tokenRevocationService.isRevoked(userId, refreshIssuedAt)) {
                    request.setAttribute("currentUser", user);
                    UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                            user, null,
                            permissionService.getUserPermissionCodes(user.getId())
                                    .stream()
                                    .map(SimpleGrantedAuthority::new)
                                    .toList());
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            } catch (Exception e) {
                log.warn("Failed to load user during silent refresh: {}", e.getMessage());
            }
        }
    }

    private void clearAuthCookies(HttpServletResponse response) {
        try {
            cookieUtil.clearAccessToken(response);
            cookieUtil.clearRefreshToken(response);
        } catch (Exception e) {
            log.debug("Failed to clear auth cookies: {}", e.getMessage());
        }
    }

    private String extractFromHeader(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return null;
    }

    private String extractFromCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (ACCESS_TOKEN_COOKIE.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    private String extractRefreshTokenFromCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (REFRESH_TOKEN_COOKIE.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }
}