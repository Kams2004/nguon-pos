package com.nguonpos.auth.user;

import com.nguonpos.auth.audit.AuditService;
import com.nguonpos.auth.config.JwtService;
import io.jsonwebtoken.Claims;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/auth")
public class AuthController {

    private final AppUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuditService audit;

    public AuthController(AppUserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService, AuditService audit) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.audit = audit;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        AppUser user = userRepository.findByUsernameAndActiveTrue(request.username()).orElse(null);
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            audit.recordAs(user != null ? user.getId() : null, request.username(), "AUTH", "LOGIN_FAILED", "USER",
                    user != null ? user.getId() : null, "Échec de connexion pour l'identifiant « " + request.username() + " »");
            throw new BadCredentialsException("Identifiants invalides");
        }
        if (user.isMustChangePassword()) {
            audit.recordAs(user.getId(), user.getFullName(), "AUTH", "LOGIN", "USER", user.getId(),
                    user.getFullName() + " s'est connecté(e) — doit choisir un nouveau mot de passe");
            return response(user, jwtService.generatePasswordChangeToken(user), true);
        }
        audit.recordAs(user.getId(), user.getFullName(), "AUTH", "LOGIN", "USER", user.getId(),
                user.getFullName() + " s'est connecté(e)");
        return response(user, jwtService.generateToken(user), false);
    }

    private static LoginResponse response(AppUser user, String token, boolean mustChangePassword) {
        return new LoginResponse(
                token, user.getId(), user.getUsername(), user.getFullName(),
                user.getRole(), user.getEstablishmentId(), user.singleGateId(), user.gateIdList(), mustChangePassword
        );
    }

    /**
     * Choosing a new password. With the token of a first sign-in (role
     * PASSWORD_CHANGE) the current password was just given; otherwise it is
     * asked again. Answers like a sign-in, with a full token.
     */
    @PostMapping("/password")
    @Transactional
    public LoginResponse changePassword(@AuthenticationPrincipal Claims claims, @Valid @RequestBody ChangePasswordRequest request) {
        AppUser user = userRepository.findById(UUID.fromString(claims.get("userId", String.class)))
                .filter(AppUser::isActive)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "UNKNOWN_USER"));
        boolean firstSignIn = "PASSWORD_CHANGE".equals(claims.get("role", String.class));
        if (!firstSignIn && (request.currentPassword() == null || !passwordEncoder.matches(request.currentPassword(), user.getPasswordHash()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "WRONG_CURRENT_PASSWORD");
        }
        String pw = request.newPassword();
        if (!strong(pw, user.getUsername())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "PASSWORD_TOO_WEAK");
        if (passwordEncoder.matches(pw, user.getPasswordHash())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SAME_PASSWORD");
        user.setPasswordHash(passwordEncoder.encode(pw));
        user.setMustChangePassword(false);
        user.setUpdatedAt(java.time.Instant.now());
        userRepository.save(user);
        audit.recordAs(user.getId(), user.getFullName(), "AUTH", "PASSWORD_CHANGED", "USER", user.getId(),
                user.getFullName() + " a changé son mot de passe");
        return response(user, jwtService.generateToken(user), false);
    }

    /** At least 10 characters, with a letter and a digit, and not the username. */
    static boolean strong(String pw, String username) {
        if (pw == null || pw.length() < 10 || pw.length() > 200) return false;
        if (pw.equalsIgnoreCase(username)) return false;
        return pw.chars().anyMatch(Character::isLetter) && pw.chars().anyMatch(Character::isDigit);
    }

    public record ChangePasswordRequest(@jakarta.validation.constraints.Size(max = 200) String currentPassword,
                                        @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 200) String newPassword) {
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal Claims claims) {
        // Tokens are stateless; this only journals the explicit logout.
        if (claims != null) {
            audit.record(claims, "AUTH", "LOGOUT", "USER", AuditService.actorId(claims),
                    AuditService.actorName(claims) + " s'est déconnecté(e)");
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/me")
    public ResponseEntity<MeResponse> me(@RequestHeader("Authorization") String authHeader) {
        String token = authHeader.replaceFirst("^Bearer ", "");
        var claims = jwtService.parseClaims(token);
        UUID userId = UUID.fromString(claims.get("userId", String.class));
        return userRepository.findById(userId)
                .map(u -> new MeResponse(u.getId(), u.getUsername(), u.getFullName(), u.getRole(), u.getEstablishmentId(), u.singleGateId(), u.gateIdList()))
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // Deliberately not the raw AppUser entity — never serialize passwordHash
    // back out, even though it's a one-way bcrypt hash.
    public record MeResponse(UUID id, String username, String fullName, Role role, UUID establishmentId, UUID assignedGateId,
                             java.util.List<UUID> gateIds) {
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ErrorBody> handleBadCredentials(BadCredentialsException ex) {
        return ResponseEntity.status(401).body(new ErrorBody(ex.getMessage()));
    }

    public record ErrorBody(String message) {
    }
}
