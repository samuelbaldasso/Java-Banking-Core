package com.sbaldasso.java_banking_core.infrastructure.encryption;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class EncryptionConfigTest {

    @ParameterizedTest
    @ValueSource(strings = { "", "   " })
    void shouldRefuseToStartWithoutKey(String key) {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> new EncryptionConfig(key));

        assertTrue(error.getMessage().contains("ENCRYPTION_KEY"));
    }

    @Test
    void shouldNotDecryptWithAnotherKey() {
        String encrypted = new EncryptionConfig("first-key").stringEncryptor().encrypt("0001-123456");

        assertEquals("0001-123456", new EncryptionConfig("first-key").stringEncryptor().decrypt(encrypted));
        assertThrows(RuntimeException.class,
                () -> new EncryptionConfig("second-key").stringEncryptor().decrypt(encrypted));
    }
}
