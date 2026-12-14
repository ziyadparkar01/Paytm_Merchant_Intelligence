package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.AuthConfigResponse;
import com.example.merchantintelligence.dto.AuthResponse;
import com.example.merchantintelligence.dto.UserProfileResponse;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.security.GoogleTokenVerifier;
import com.example.merchantintelligence.security.GoogleTokenVerifier.GoogleUserClaims;
import com.example.merchantintelligence.security.JwtSessionService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Handles Google Sign-In verification, user provisioning, and backend session issuance.
 */
@Service
public class AuthService {

  private static final String DEMO_SUB = "DEMO-MERCHANT-LOCAL";
  private static final String DEMO_EMAIL = "demo@metrostores.local";

  private final String googleClientId;
  private final Boolean explicitDemoLoginFlag;
  private final String adminEmail;
  private final MerchantUserRepository userRepository;
  private final GoogleTokenVerifier googleTokenVerifier;
  private final JwtSessionService jwtSessionService;

  public AuthService(
      String googleClientId,
      String demoLoginFlag,
      MerchantUserRepository userRepository,
      GoogleTokenVerifier googleTokenVerifier,
      JwtSessionService jwtSessionService) {
    this(googleClientId, demoLoginFlag, "", userRepository, googleTokenVerifier, jwtSessionService);
  }

  @Autowired
  public AuthService(
      @Value("${app.auth.google-client-id:}") String googleClientId,
      @Value("${app.auth.demo-login-enabled:}") String demoLoginFlag,
      @Value("${app.admin.email:ziyadparkar01@gmail.com}") String adminEmail,
      MerchantUserRepository userRepository,
      GoogleTokenVerifier googleTokenVerifier,
      JwtSessionService jwtSessionService) {
    this.googleClientId = googleClientId == null ? "" : googleClientId.trim();
    this.explicitDemoLoginFlag = parseOptionalBoolean(demoLoginFlag);
    this.adminEmail = adminEmail == null ? "" : adminEmail.trim();
    this.userRepository = userRepository;
    this.googleTokenVerifier = googleTokenVerifier;
    this.jwtSessionService = jwtSessionService;
  }

  public AuthConfigResponse getConfig() {
    return new AuthConfigResponse(
        isGoogleEnabled(),
        isGoogleEnabled() ? googleClientId : "",
        isDemoLoginEnabled()
    );
  }

  public AuthResponse loginWithGoogle(String idToken) {
    if (!isGoogleEnabled()) {
      throw new IllegalStateException("Google Sign-In is not configured. Set GOOGLE_CLIENT_ID on the server.");
    }

    GoogleUserClaims claims = googleTokenVerifier.verifyIdToken(idToken, googleClientId);
    LocalDateTime now = LocalDateTime.now();

    MerchantUser user = userRepository.findByGoogleSub(claims.subject())
        .orElseGet(() -> userRepository.findByEmailIgnoreCase(claims.email()).orElse(null));

    if (user == null) {
      user = new MerchantUser(
          claims.subject(),
          claims.email(),
          claims.fullName(),
          claims.pictureUrl(),
          claims.fullName(),
          "GOOGLE",
          now,
          now
      );
      user.switchActiveMerchant(privateWorkspaceId(claims.subject()), claims.fullName());
    } else {
      user.recordLogin(claims.fullName(), claims.pictureUrl(), now);
      String currentMerchant = user.getActiveMerchantId();
      boolean shouldIsolate = Transaction.DEFAULT_DEMO_MERCHANT_ID.equalsIgnoreCase(currentMerchant)
          || (!isAdminEmail(claims.email()) && currentMerchant.toLowerCase().startsWith("rzp_"));
      if (shouldIsolate) {
        user.switchActiveMerchant(privateWorkspaceId(claims.subject()), claims.fullName());
      }
    }

    MerchantUser saved = userRepository.save(user);
    String token = jwtSessionService.issueToken(saved);
    return new AuthResponse(token, UserProfileResponse.from(saved));
  }

  public AuthResponse loginAsDemoMerchant() {
    if (!isDemoLoginEnabled()) {
      throw new AccessDeniedException("Demo preview sign-in is disabled when Google Sign-In is enforced.");
    }

    LocalDateTime now = LocalDateTime.now();
    MerchantUser user = userRepository.findByGoogleSub(DEMO_SUB)
        .orElseGet(() -> new MerchantUser(
            DEMO_SUB,
            DEMO_EMAIL,
            "Metro Stores (Demo)",
            null,
            "Metro Stores",
            "DEMO_PREVIEW",
            now,
            now
        ));

    user.recordLogin("Metro Stores (Demo)", null, now);
    MerchantUser saved = userRepository.save(user);
    String token = jwtSessionService.issueToken(saved);
    return new AuthResponse(token, UserProfileResponse.from(saved));
  }

  public UserProfileResponse getProfile(String subject) {
    return userRepository.findByGoogleSub(subject)
        .map(UserProfileResponse::from)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user record not found."));
  }

  public boolean isGoogleEnabled() {
    return !googleClientId.isBlank();
  }

  public boolean isDemoLoginEnabled() {
    return Boolean.TRUE.equals(explicitDemoLoginFlag);
  }

  private boolean isAdminEmail(String email) {
    return !adminEmail.isBlank() && email != null && adminEmail.equalsIgnoreCase(email.trim());
  }

  public static String privateWorkspaceId(String subject) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(subject.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder("USER_");
      for (int i = 0; i < 6; i++) {
        hex.append(String.format("%02x", hash[i]));
      }
      return hex.toString();
    } catch (Exception ex) {
      return "USER_" + Integer.toHexString(subject.hashCode());
    }
  }

  private Boolean parseOptionalBoolean(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    return Boolean.parseBoolean(raw.trim());
  }
}
