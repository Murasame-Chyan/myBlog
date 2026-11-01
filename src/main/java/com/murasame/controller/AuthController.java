package com.murasame.controller;

import com.murasame.config.JwtProperties;
import com.murasame.entity.Users;
import com.murasame.service.LoginAttemptService;
import com.murasame.service.LoginLogService;
import com.murasame.service.MailService;
import com.murasame.service.TokenRevocationService;
import com.murasame.service.UserService;
import com.murasame.util.CaptchaUtil;
import com.murasame.util.EmailUtil;
import com.murasame.util.JwtUtil;
import com.murasame.util.ReturnUtil;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@RequestMapping("/auth")
@Controller
@Validated
@Tag(name = "认证接口", description = "登录、注册、登出、刷新令牌")
public class AuthController {

    @Resource
    private UserService userService;

    @Resource
    private LoginAttemptService loginAttemptService;

    @Resource
    private LoginLogService loginLogService;

    @Resource
    private MailService mailService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private JwtUtil jwtUtil;

    @Resource
    private JwtProperties jwtProperties;

    @Resource
    private TokenRevocationService tokenRevocationService;

    @Resource
    private com.murasame.util.CookieUtil cookieUtil;

    // 登录：验证码校验 → 锁定检查 → 密码验证 → 写双 HttpOnly Cookie（access_token + refresh_token）
    @ResponseBody
    @PostMapping("/login")
    public Map<String, Object> login(
            @NotBlank(message = "邮箱不能为空")
            @Email(message = "邮箱格式不正确")
            @Size(max = 255) @RequestParam String email,
            @NotBlank(message = "密码不能为空")
            @Size(max = 255) @RequestParam String password,
            @NotBlank(message = "验证码不能为空")
            @RequestParam String captchaCode,
            @NotBlank(message = "验证码令牌不能为空")
            @RequestParam String captchaToken,
            HttpServletResponse response,
            HttpServletRequest request) {

        email = EmailUtil.normalize(email);
        if (email == null) {
            return ReturnUtil.error("邮箱格式不正确");
        }

        String lockMsg = loginAttemptService.checkLocked(email);
        if (lockMsg != null) return ReturnUtil.error(lockMsg);

        String captchaKey = "captcha:" + captchaToken;
        String stored = stringRedisTemplate.opsForValue().get(captchaKey);
        if (stored == null) return ReturnUtil.error("验证码已过期，请刷新后重试");
        if (!captchaCode.equalsIgnoreCase(stored)) {
            // 验证码一次性：失败立即作废，避免同一 token 被反复猜测
            stringRedisTemplate.delete(captchaKey);
            return ReturnUtil.error("图形验证码错误");
        }
        stringRedisTemplate.delete(captchaKey);

        Users user = userService.login(email, password);
        if (user == null) {
            loginAttemptService.recordFailedAttempt(email);
            loginLogService.recordLogin(null, email, 0, request);
            return ReturnUtil.error("邮箱或密码错误");
        }

        loginAttemptService.resetAttempts(email);
        loginLogService.recordLogin(user.getId(), user.getEmail(), 1, request);

        // 双 Cookie 投递：access_token Path=/，refresh_token Path=/auth/refresh
        String accessToken = jwtUtil.generateAccessToken(user.getId(), user.getEmail(), user.getNickname());
        String refreshToken = jwtUtil.generateRefreshToken(user.getId());
        cookieUtil.writeAccessToken(response, accessToken, (int)(jwtProperties.getAccessTokenExpiration() / 1000));
        cookieUtil.writeRefreshToken(response, refreshToken, (int)(jwtProperties.getRefreshTokenExpiration() / 1000));

        return ReturnUtil.success("登录成功", Map.of(
                "nickname", user.getNickname() != null ? user.getNickname() : "",
                "avatar", user.getAvatar() != null ? user.getAvatar() : ""
        ));
    }

    // 注册
    @ResponseBody
    @PostMapping("/register")
    public Map<String, Object> register(
            @NotBlank @Email @Size(max = 255) @RequestParam String email,
            @NotBlank @Size(max = 32) @RequestParam String nickname,
            @NotBlank @Size(min = 6, max = 255) @RequestParam String password,
            @NotBlank @RequestParam String emailCode,
            HttpServletResponse response) {

        email = EmailUtil.normalize(email);
        if (email == null) {
            return ReturnUtil.error("邮箱格式不正确");
        }
        String codeError = verifyEmailCode("email:code:", email, emailCode);
        if (codeError != null) {
            return ReturnUtil.error(codeError);
        }

        try {
            Users user = userService.register(email, nickname, password);
            String accessToken = jwtUtil.generateAccessToken(user.getId(), user.getEmail(), user.getNickname());
            String refreshToken = jwtUtil.generateRefreshToken(user.getId());

            cookieUtil.writeAccessToken(response, accessToken, (int)(jwtProperties.getAccessTokenExpiration() / 1000));
            cookieUtil.writeRefreshToken(response, refreshToken, (int)(jwtProperties.getRefreshTokenExpiration() / 1000));

            return ReturnUtil.success("注册成功", Map.of(
                    "nickname", user.getNickname(),
                    "avatar", user.getAvatar() != null ? user.getAvatar() : ""
            ));
        } catch (IllegalArgumentException e) {
            return ReturnUtil.error(e.getMessage());
        }
    }

    // 图形验证码：返回 captchaToken 响应头 + 图片
    @GetMapping("/captcha")
    public void captcha(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!allowByIp(request, "rate:captcha:", 30, 60)) {
            response.setStatus(429);
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("too many requests");
            return;
        }
        String captchaToken = UUID.randomUUID().toString().replace("-", "");
        String code = CaptchaUtil.generateCode();
        stringRedisTemplate.opsForValue().set("captcha:" + captchaToken, code, Duration.ofMinutes(5));
        response.setContentType("image/png");
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.setHeader("Pragma", "no-cache");
        response.setHeader("Expires", "0");
        response.setHeader("X-Captcha-Token", captchaToken);
        ImageIO.write(CaptchaUtil.generateImage(code), "png", response.getOutputStream());
    }

    // 发送邮箱验证码（注册用）
    @ResponseBody
    @PostMapping("/send-code")
    public Map<String, Object> sendCode(
            @NotBlank @Email @Size(max = 255) @RequestParam String email,
            HttpServletRequest request) {
        email = EmailUtil.normalize(email);
        if (email == null) {
            return ReturnUtil.error("邮箱格式不正确");
        }
        if (!allowByIp(request, "rate:email-code:", 5, 60)) {
            return ReturnUtil.error("请求过于频繁，请稍后再试");
        }
        stringRedisTemplate.delete("email:code:attempts:" + email);
        String limitKey = "email:code:limit:" + email;
        if (Boolean.TRUE.equals(stringRedisTemplate.hasKey(limitKey))) {
            Long remaining = stringRedisTemplate.getExpire(limitKey, java.util.concurrent.TimeUnit.SECONDS);
            return ReturnUtil.error("请等待 " + (remaining != null ? remaining : 60) + " 秒后再发送验证码");
        }
        String code = String.format("%06d", ThreadLocalRandom.current().nextInt(1000000));
        stringRedisTemplate.opsForValue().set("email:code:" + email, code, Duration.ofMinutes(5));
        stringRedisTemplate.opsForValue().set(limitKey, "1", Duration.ofSeconds(60));
        if (!mailService.sendVerificationCode(email, code)) {
            stringRedisTemplate.delete("email:code:" + email);
            stringRedisTemplate.delete(limitKey);
            return ReturnUtil.error("验证码发送失败，请稍后重试");
        }
        return ReturnUtil.success("验证码已发送");
    }

    // 发送重置密码验证码
    @ResponseBody
    @PostMapping("/send-reset-code")
    public Map<String, Object> sendResetCode(
            @NotBlank @Email @Size(max = 255) @RequestParam String email,
            HttpServletRequest request) {
        email = EmailUtil.normalize(email);
        if (email == null) {
            return ReturnUtil.error("邮箱格式不正确");
        }
        if (!allowByIp(request, "rate:email-reset:", 5, 60)) {
            return ReturnUtil.error("请求过于频繁，请稍后再试");
        }
        if (userService.getUserByEmail(email) == null) return ReturnUtil.error("该邮箱未注册");
        stringRedisTemplate.delete("email:code:attempts:" + email);
        String limitKey = "email:reset:limit:" + email;
        if (Boolean.TRUE.equals(stringRedisTemplate.hasKey(limitKey))) {
            Long remaining = stringRedisTemplate.getExpire(limitKey, java.util.concurrent.TimeUnit.SECONDS);
            return ReturnUtil.error("请等待 " + (remaining != null ? remaining : 60) + " 秒后再发送验证码");
        }
        String code = String.format("%06d", ThreadLocalRandom.current().nextInt(1000000));
        stringRedisTemplate.opsForValue().set("email:reset:" + email, code, Duration.ofMinutes(5));
        stringRedisTemplate.opsForValue().set(limitKey, "1", Duration.ofSeconds(60));
        if (!mailService.sendVerificationCode(email, code)) {
            stringRedisTemplate.delete("email:reset:" + email);
            stringRedisTemplate.delete(limitKey);
            return ReturnUtil.error("验证码发送失败，请稍后重试");
        }
        return ReturnUtil.success("验证码已发送");
    }

    // 重置密码
    @ResponseBody
    @PostMapping("/reset-password")
    public Map<String, Object> resetPassword(
            @NotBlank @Email @Size(max = 255) @RequestParam String email,
            @NotBlank @Size(min = 6, max = 255) @RequestParam String newPassword,
            @NotBlank @RequestParam String emailCode,
            HttpServletResponse response) {
        email = EmailUtil.normalize(email);
        if (email == null) {
            return ReturnUtil.error("邮箱格式不正确");
        }
        String codeError = verifyEmailCode("email:reset:", email, emailCode);
        if (codeError != null) {
            return ReturnUtil.error(codeError);
        }
        Users user = userService.getUserByEmail(email);
        try {
            userService.resetPassword(email, newPassword);
        } catch (IllegalArgumentException e) {
            return ReturnUtil.error(e.getMessage());
        }
        if (user != null) {
            // 密码已重置：吊销该用户此前签发的全部 token，并清理当前浏览器 Cookie
            tokenRevocationService.revokeAllBefore(user.getId());
            cookieUtil.clearAccessToken(response);
            cookieUtil.clearRefreshToken(response);
        }
        return ReturnUtil.success("密码重置成功");
    }

    // 获取当前登录状态
    @ResponseBody
    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest request) {
        Users user = (Users) request.getAttribute("currentUser");
        if (user != null) {
            return ReturnUtil.custom(200, "已登录", Map.of(
                    "loggedIn", true,
                    "nickname", user.getNickname() != null ? user.getNickname() : "",
                    "avatar", user.getAvatar() != null ? user.getAvatar() : ""
            ));
        }
        return ReturnUtil.custom(200, "未登录", Map.of("loggedIn", false));
    }

    // 登出：将 access_token 和 refresh_token 的 jti 写入 Redis 黑名单，清除 Cookie
    @ResponseBody
    @PostMapping("/logout")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        String accessToken = extractAccessTokenFromCookie(request);
        if (accessToken == null) {
            String authHeader = request.getHeader("Authorization");
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                accessToken = authHeader.substring(7);
            }
        }
        if (accessToken != null) {
            blacklistToken(accessToken);
        }
        String refreshToken = extractRefreshTokenFromCookie(request);
        if (refreshToken != null) {
            blacklistToken(refreshToken);
        }
        cookieUtil.clearAccessToken(response);
        cookieUtil.clearRefreshToken(response);
        return ReturnUtil.success("已登出");
    }

    private void blacklistToken(String token) {
        String jti = jwtUtil.getJti(token);
        long remaining = jwtUtil.getRemainingMillis(token);
        if (jti != null && remaining > 0) {
            stringRedisTemplate.opsForValue().set(
                    "jwt:blacklist:" + jti, "1",
                    Duration.ofMillis(remaining));
        }
    }

    // 从 Cookie 提取 access_token
    private String extractAccessTokenFromCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if ("access_token".equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    // 刷新令牌：验证 refresh_token → 黑名单检查 → 签发新 access_token + 新 refresh_token（轮换）
    @ResponseBody
    @PostMapping("/refresh")
    public Map<String, Object> refresh(HttpServletRequest request, HttpServletResponse response) {
        String refreshToken = extractRefreshTokenFromCookie(request);
        if (refreshToken == null) {
            return ReturnUtil.unauthorized("缺少刷新令牌");
        }
        if (!jwtUtil.isValidToken(refreshToken) || !jwtUtil.isRefreshToken(refreshToken)) {
            return ReturnUtil.unauthorized("无效的刷新令牌");
        }
        String jti = jwtUtil.getJti(refreshToken);
        if (jti != null && Boolean.TRUE.equals(stringRedisTemplate.hasKey("jwt:blacklist:" + jti))) {
            // filter 可能已并发续期，尝试读 refresh-result 回退
            String cached = stringRedisTemplate.opsForValue().get("jwt:refresh-result:" + jti);
            if (cached != null) {
                return ReturnUtil.success("令牌已刷新");
            }
            return ReturnUtil.unauthorized("令牌已被撤销，请重新登录");
        }
        Long userId = jwtUtil.getUserIdFromToken(refreshToken);
        if (userId == null) return ReturnUtil.unauthorized("无效的刷新令牌");

        Users user = userService.getUserById(userId);
        if (user == null) return ReturnUtil.unauthorized("用户不存在");
        if (user.getStatus() != null && user.getStatus() == 1) {
            cookieUtil.clearAccessToken(response);
            cookieUtil.clearRefreshToken(response);
            return ReturnUtil.unauthorized("账号已被禁用");
        }
        if (tokenRevocationService.isRevoked(user.getId(), jwtUtil.getIssuedAt(refreshToken))) {
            cookieUtil.clearAccessToken(response);
            cookieUtil.clearRefreshToken(response);
            return ReturnUtil.unauthorized("登录状态已失效，请重新登录");
        }

        // 旧 refresh token 加入黑名单
        blacklistToken(refreshToken);

        // 签发新双 token
        String newAccessToken = jwtUtil.generateAccessToken(user.getId(), user.getEmail(), user.getNickname());
        String newRefreshToken = jwtUtil.generateRefreshToken(user.getId());
        cookieUtil.writeAccessToken(response, newAccessToken, (int)(jwtProperties.getAccessTokenExpiration() / 1000));
        cookieUtil.writeRefreshToken(response, newRefreshToken, (int)(jwtProperties.getRefreshTokenExpiration() / 1000));

        return ReturnUtil.success("令牌已刷新");
    }

    // ==================== 认证加固辅助 ====================

    /** 校验邮箱验证码：失败计数达 5 次即作废验证码，成功则删除 */
    private String verifyEmailCode(String keyPrefix, String email, String code) {
        String codeKey = keyPrefix + email;
        String attemptKey = "email:code:attempts:" + email;
        String stored = stringRedisTemplate.opsForValue().get(codeKey);
        if (stored == null) {
            return "邮箱验证码已过期，请重新获取";
        }
        String attempts = stringRedisTemplate.opsForValue().get(attemptKey);
        if (attempts != null) {
            try {
                if (Integer.parseInt(attempts) >= 5) {
                    stringRedisTemplate.delete(codeKey);
                    stringRedisTemplate.delete(attemptKey);
                    return "验证码错误次数过多，请重新获取";
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (!code.equals(stored)) {
            Long count = stringRedisTemplate.opsForValue().increment(attemptKey);
            if (count != null && count == 1) {
                stringRedisTemplate.expire(attemptKey, Duration.ofMinutes(5));
            }
            return "邮箱验证码错误";
        }
        stringRedisTemplate.delete(codeKey);
        stringRedisTemplate.delete(attemptKey);
        return null;
    }

    /** 简易 IP 维度限流：窗口期内超过 limit 次返回 false */
    private boolean allowByIp(HttpServletRequest request, String keyPrefix, int limit, int windowSeconds) {
        try {
            String key = keyPrefix + getClientIp(request);
            Long count = stringRedisTemplate.opsForValue().increment(key);
            if (count != null && count == 1) {
                stringRedisTemplate.expire(key, Duration.ofSeconds(windowSeconds));
            }
            return count == null || count <= limit;
        } catch (Exception e) {
            return true;
        }
    }

    private String getClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            // 取最后一个：nginx 用 proxy_add_x_forwarded_for 追加时最后一个是真实客户端。
            // 生产环境务必在 nginx 用 proxy_set_header X-Forwarded-For $remote_addr 覆盖，防止伪造。
            String[] parts = forwarded.split(",");
            return parts[parts.length - 1].trim();
        }
        return request.getRemoteAddr();
    }

    // 从 Cookie 提取 refresh_token（路径限制为 /auth/refresh，仅在该路径下携带）
    private String extractRefreshTokenFromCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if ("refresh_token".equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }
}
