package com.murasame.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EmailUtilTest {

    @Test
    void normalize_trimsAndLowercases() {
        assertEquals("user@example.com", EmailUtil.normalize("  User@Example.COM  "));
    }

    @Test
    void normalize_handlesNullOrBlank() {
        assertNull(EmailUtil.normalize(null));
        assertNull(EmailUtil.normalize("   "));
    }
}