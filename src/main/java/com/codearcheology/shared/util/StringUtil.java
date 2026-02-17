package com.codearcheology.shared.util;

/**
 * Utility class for string operations
 */
public class StringUtil {

    private StringUtil() {
        throw new IllegalStateException("Utility class");
    }

    public static boolean isEmpty(String str) {
        return str == null || str.trim().isEmpty();
    }

    public static boolean isNotEmpty(String str) {
        return !isEmpty(str);
    }

    public static String sanitize(String input) {
        return input != null ? input.trim() : null;
    }
}
