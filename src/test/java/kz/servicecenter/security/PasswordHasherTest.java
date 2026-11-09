package kz.servicecenter.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {
    @Test void saltsAreIndependentAndPasswordWhitespaceIsPreserved() {
        var hasher = new PasswordHasher();
        var password = "  Unicode пароль 123!  ".toCharArray();
        var first = hasher.hash(password);
        var second = hasher.hash(password);
        assertNotEquals(first, second);
        assertTrue(hasher.verify(password, first));
        assertTrue(hasher.verify(password, second));
        assertFalse(hasher.verify("Unicode пароль 123!".toCharArray(), first));
        for (var corrupt : new String[]{"plain text", "pbkdf2-sha256$999999999$a$b", "pbkdf2-sha256$600000$?$?"}) {
            assertFalse(hasher.verify(password, corrupt));
        }
        assertFalse(hasher.verify(new char[129], first));
    }
}
