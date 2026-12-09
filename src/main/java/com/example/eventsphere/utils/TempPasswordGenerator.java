package com.example.eventsphere.utils;

import java.security.SecureRandom;

/** Generates random temporary passwords (cryptographically secure, no look-alike characters). */
public final class TempPasswordGenerator {

    // No 0/O, 1/I/l so it is easy to read out loud or type.
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private TempPasswordGenerator() {
    }

    public static String generate() {
        return generate(12);
    }

    public static String generate(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}