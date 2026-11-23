package com.murasame.config;

import com.murasame.service.PermissionService;
import com.murasame.service.TokenRevocationService;
import com.murasame.service.UserService;
import com.murasame.util.CookieUtil;
import com.murasame.util.JwtUtil;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.List;

@Configuration
@MapperScan("com.murasame.mapper")
public class SecurityConfiguration {

    private final JwtUtil jwtUtil;
    private final JwtAuthenticationEntryPoint entryPoint;
    private final StringRedisTemplate redisTemplate;
    private final UserService userService;
    private final CookieUtil cookieUtil;
    private final JwtProperties jwtProperties;
    private final PermissionService permissionService;
    private final TokenRevocationService tokenRevocationService;

    /** 认证相关 Redis 故障策略：open=放行保可用（默认）；closed=拒绝保安全 */
    @Value("${security.auth.redis-failure-mode:open}")
    private String redisFailureMode;

    public SecurityConfiguration(JwtUtil jwtUtil,
                                 JwtAuthenticationEntryPoint entryPoint,
                                 StringRedisTemplate redisTemplate,
                                 UserService userService,
                                 CookieUtil cookieUtil,
                                 JwtProperties jwtProperties,
                                 PermissionService permissionService,
                                 TokenRevocationService tokenRevocationService) {
        this.jwtUtil = jwtUtil;
        this.entryPoint = entryPoint;
        this.redisTemplate = redisTemplate;
        this.userService = userService;
        this.cookieUtil = cookieUtil;
        this.jwtProperties = jwtProperties;
        this.permissionService = permissionService;
        this.tokenRevocationService = tokenRevocationService;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        // 收紧跨域白名单（同源部署时这些其实用不到；保留本地开发与正式域名）
        config.setAllowedOriginPatterns(List.of(
                "https://www.murasameblog.top",
                "https://murasameblog.top",
                "http://localhost:8080",
                "http://127.0.0.1:8080"));
        config.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(false);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .authorizeHttpRequests(auth -> {
                    // 静态资源放行
                    auth.requestMatchers("/static/**", "/dist/**",
                            "/css/**", "/js/**", "/images/**", "/pics/**").permitAll();
                    // 管理端登录接口放行（否则"未登录→不能调登录接口"死锁）
                    auth.requestMatchers("/api/admin/auth/login").permitAll();
                    // 管理端其他接口必须登录（更细粒度权限由 @RequirePermission + AOP 控制）
                    auth.requestMatchers("/api/admin/**").authenticated();
                    // 求职进度模块 API 必须登录；页面 /career/** 不在此列，由 CareerController 重定向到首页
                    auth.requestMatchers("/api/career/**").authenticated();
                    // 写操作端点必须认证（替代原 UserInterceptor 路径拦截）
                    auth.requestMatchers(
                            "/blogs/publish/**",
                            "/blogs/update/**",
                            "/blogs/delete/**",
                            "/blogs/like/**",
                            "/blogs/unlike/**",
                            "/blogs/recover/**",
                            "/blogs/uploadCover",
                            "/user/comment/add",
                            "/user/avatar/upload",
                            "/api/upload/**",
                            "/tags",
                            "/user/settings/**",
                            "/user/profile/update",
                            "/sign-in",
                            "/sign-in/makeup").authenticated();
                    // 其余放行（页面渲染、公开 API、登录注册等）
                    auth.anyRequest().permitAll();
                })
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler((request, response, ex) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":403,\"msg\":\"权限不足\"}");
                        }))
                .headers(headers -> headers
                        .frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin)
                        // 低风险 CSP：只限制外部页面嵌入、插件与 <base>，不加 script-src，避免破坏 CDN/内联脚本
                        .contentSecurityPolicy(csp -> csp.policyDirectives("frame-ancestors 'self'; object-src 'none'; base-uri 'self'")))
                .addFilterBefore(new JwtAuthenticationFilter(jwtUtil, redisTemplate, userService, cookieUtil, jwtProperties, permissionService, tokenRevocationService, redisFailureMode), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    // 从源头禁止 HttpSession 创建：拦截 getSession() 返回 null，杜绝 JSESSIONID
    @Bean
    public FilterRegistrationBean<Filter> disableSessionCreation() {
        Filter filter = (req, res, chain) -> {
            chain.doFilter(new NoSessionRequestWrapper((HttpServletRequest) req), res);
        };
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(Integer.MIN_VALUE);
        return registration;
    }

    private static class NoSessionRequestWrapper extends HttpServletRequestWrapper {
        public NoSessionRequestWrapper(HttpServletRequest request) {
            super(request);
        }

        @Override
        public HttpSession getSession(boolean create) {
            if (create) return null;
            return super.getSession(false);
        }

        @Override
        public HttpSession getSession() {
            return getSession(false);
        }
    }
}
