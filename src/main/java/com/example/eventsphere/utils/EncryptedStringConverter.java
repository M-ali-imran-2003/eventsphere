package com.example.eventsphere.utils;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Encrypts a column on the way into the database and decrypts it on the way out. */
@Converter
public class EncryptedStringConverter implements AttributeConverter<String, String> {

    private SecretCipher cipher;

    private SecretCipher cipher() {
        if (cipher == null) cipher = new SecretCipher(System.getenv("PAYMENT_ENCRYPTION_KEY"));
        return cipher;
    }

    @Override
    public String convertToDatabaseColumn(String value) {
        return value == null ? null : cipher().encrypt(value);
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        return stored == null ? null : cipher().decrypt(stored);
    }
}
