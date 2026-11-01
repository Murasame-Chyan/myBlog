package com.murasame.util;

import java.util.Locale;

/**
 * 邮箱规范化工具：认证相关入口统一 trim + 小写，
 * 避免"大小写变体绕过登录失败锁定"以及注册/重置时的 key 不一致。
 */
public final class EmailUtil {

    private EmailUtil() {
    }

    public static String normalize(String email) {
        if (email == null) {
            return null;
        }
        String value = email.trim();
        if (value.isEmpty()) {
            return null;
        }
        return value.toLowerCase(Locale.ROOT);
    }
}