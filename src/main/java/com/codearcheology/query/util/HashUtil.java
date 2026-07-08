package com.codearcheology.query.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Hashing utility for generating deterministic cache keys.
 *
 * <p>Used by {@link com.codearcheology.query.controller.ChatController} to build
 * Redis cache keys from {@code repositoryId + userQuestion}.
 */
public class HashUtil {

    private HashUtil() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Computes a SHA-256 hash of the input string.
     *
     * @param input the string to hash (e.g. {@code repositoryId + userQuestion})
     * @return lowercase hex-encoded SHA-256 digest (64 characters)
     */
    public static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }
}
