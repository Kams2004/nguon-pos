package com.nguonpos.auth.user;

import com.nguonpos.auth.config.JwtService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordChangeTest {

    @Test
    void aNewPasswordHasTenCharactersLettersAndADigitAndIsNotTheUsername() {
        assertThat(AuthController.strong("Festival2026", "admin")).isTrue();
        assertThat(AuthController.strong("Fest2026", "admin")).isFalse();      // too short
        assertThat(AuthController.strong("festivalnguon", "admin")).isFalse(); // no digit
        assertThat(AuthController.strong("1234567890", "admin")).isFalse();    // no letter
        assertThat(AuthController.strong("Admin12345", "admin12345")).isFalse();
        assertThat(AuthController.strong(null, "admin")).isFalse();
    }

    @Test
    void theFirstSignInTokenOnlyAllowsChoosingAPassword() {
        JwtService jwt = new JwtService("0123456789abcdef0123456789abcdef0123456789abcdef");
        AppUser admin = AppUser.builder().id(UUID.randomUUID()).establishmentId(UUID.randomUUID()).username("admin")
                .fullName("Administrateur").role(Role.SUPER_ADMIN).active(true).mustChangePassword(true)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        var claims = jwt.parseClaims(jwt.generatePasswordChangeToken(admin));
        assertThat(claims.get("role", String.class)).isEqualTo("PASSWORD_CHANGE");
        assertThat(claims.getExpiration().toInstant()).isBefore(Instant.now().plusSeconds(16 * 60));
    }
}
