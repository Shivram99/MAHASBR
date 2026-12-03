package com.mahasbr.controller;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.mahasbr.UserMapper;
import com.mahasbr.dto.LoggedInUserResponse;
import com.mahasbr.dto.UserDto;
import com.mahasbr.entity.AuditLog;
import com.mahasbr.entity.RefreshTokenEntity;
import com.mahasbr.entity.User;
import com.mahasbr.model.LoginRequest;
import com.mahasbr.repository.AuditLogRepository;
import com.mahasbr.repository.RoleRepository;
import com.mahasbr.repository.UserRepository;
import com.mahasbr.response.JwtResponse;
import com.mahasbr.service.AuditLogService;
import com.mahasbr.service.LoggedInUserService;
import com.mahasbr.service.RefreshTokenService;
import com.mahasbr.service.TokenBlacklistService;
import com.mahasbr.service.UserDetailsImpl;
import com.mahasbr.service.UserDetailsServiceImpl;
import com.mahasbr.util.JwtUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

//@CrossOrigin(origins = "http://localhost:4200", maxAge = 3600)
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class LoginController {
	
	private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder encoder;
    private final JwtUtils jwtUtils;
    
    private final RefreshTokenService refreshTokenService;
    private final UserMapper userMapper;
    
    private final AuditLogRepository auditLogRepository;
    
    private final AuditLogService auditService;
    
    private final TokenBlacklistService tokenBlacklistService;

    private final LoggedInUserService loggedInUserService;

    private final UserDetailsServiceImpl userDetailsService;

    private static final Logger logger = LoggerFactory.getLogger(LoginController.class);

    static final String REFRESH_COOKIE = "refresh_token";

    /** Set true behind HTTPS (prod) so the browser only sends the refresh cookie over TLS. */
    @Value("${mahasbr.auth.refresh-cookie-secure:false}")
    private boolean refreshCookieSecure;

    /** Lax works when the Angular app and the API share a site; use None (with secure=true) if they do not. */
    @Value("${mahasbr.auth.refresh-cookie-same-site:Lax}")
    private String refreshCookieSameSite;
	
    @PostMapping("/signin")
    public ResponseEntity<?> authenticateUser(@Valid @RequestBody LoginRequest loginRequest,
                                              BindingResult bindingResult,
                                              HttpServletRequest request,
                                              HttpServletResponse response) {

        if (bindingResult.hasErrors()) {
            Map<String, String> errors = new HashMap<>();
            bindingResult.getFieldErrors()
                    .forEach(err -> errors.put(err.getField(), err.getDefaultMessage()));
            return ResponseEntity.badRequest().body(errors);
        }

        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            loginRequest.getUsername(),
                            loginRequest.getPassword()
                    )
            );

            SecurityContextHolder.getContext().setAuthentication(authentication);
            String jwt = jwtUtils.generateJwtToken(authentication);

            UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
            List<String> roles = userDetails.getAuthorities()
                    .stream().map(a -> a.getAuthority()).toList();

            User userEntity = userRepository.findById(userDetails.getId())
                    .orElseThrow(() -> new UsernameNotFoundException("User not found"));

            UserDto userDto = userMapper.toUserDto(userEntity);
            userDto.setRoles(new HashSet<>(roles));
            userDto.setIsFirstTimeLogin(userDetails.getIsFirstTimeLogin());

            // Earlier refresh tokens are dropped, then a fresh one is set as an HttpOnly cookie.
            refreshTokenService.revoke(userDetails.getUsername());
            addRefreshCookie(response, request, refreshTokenService.createRefreshToken(userDetails.getUsername()));

            auditService.logEvent(userDetails.getUsername(), "LOGIN_SUCCESS", true, request, "User logged in", 200,request.getMethod());

            return ResponseEntity.ok(new JwtResponse(jwt, "Bearer", userDto));

        } catch (DisabledException ex) {
            auditService.logEvent(loginRequest.getUsername(), "LOGIN_FAILED_DEACTIVATED", false, request, "Account deactivated", 403,request.getMethod());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Your account has been deactivated. Please contact the administrator."));
        } catch (BadCredentialsException ex) {
            auditService.logEvent(loginRequest.getUsername(), "LOGIN_FAILED", false, request, ex.getMessage(), 401,request.getMethod());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Invalid username or password"));
        }
    }

    @GetMapping("/me")
    public ResponseEntity<LoggedInUserResponse> getCurrentUser(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equalsIgnoreCase(String.valueOf(authentication.getPrincipal()))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        return ResponseEntity.ok(loggedInUserService.getCurrentUser());
    }


    /**
     * Swaps the refresh cookie for a new short-lived access token (and rotates the cookie).
     * Public in the security config: the caller's access token has usually expired by now; the
     * refresh cookie is the credential.
     */
    @PostMapping("/refresh")
    public ResponseEntity<Map<String, String>> refresh(
            @CookieValue(name = REFRESH_COOKIE, required = false) String rawRefreshToken,
            HttpServletRequest request, HttpServletResponse response) {

        RefreshTokenEntity stored = refreshTokenService.findValid(rawRefreshToken).orElse(null);
        if (stored == null) {
            clearRefreshCookie(response, request);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Session expired. Please login again."));
        }

        UserDetailsImpl userDetails;
        try {
            userDetails = (UserDetailsImpl) userDetailsService.loadUserByUsername(stored.getUsername());
        } catch (UsernameNotFoundException ex) {
            refreshTokenService.revoke(stored.getUsername());
            clearRefreshCookie(response, request);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Session expired. Please login again."));
        }

        if (!userDetails.isEnabled()) {
            refreshTokenService.revoke(stored.getUsername());
            clearRefreshCookie(response, request);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Your account has been deactivated."));
        }

        Authentication authentication = new UsernamePasswordAuthenticationToken(userDetails, null,
                userDetails.getAuthorities());
        String jwt = jwtUtils.generateJwtToken(authentication);

        addRefreshCookie(response, request, refreshTokenService.rotate(stored));
        return ResponseEntity.ok(Map.of("token", jwt, "type", "Bearer"));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, String>> logout(@RequestHeader(value = "Authorization", required = false) String authHeader,
                                                      @CookieValue(name = REFRESH_COOKIE, required = false) String rawRefreshToken,
                                                      HttpServletRequest request, HttpServletResponse response) {

        Map<String, String> result = new HashMap<>();

        // Always end the refresh session and clear the cookie, even if the access token already expired.
        String refreshOwner = refreshTokenService.revokeByRawToken(rawRefreshToken).orElse(null);
        clearRefreshCookie(response, request);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            result.put("message", "No active session found");
            auditService.logEvent(refreshOwner != null ? refreshOwner : "Anonymous", "LOGOUT_FAILED", false, request, "No token provided", 400,request.getMethod());
            return ResponseEntity.ok(result);
        }

        String token = authHeader.substring(7);

        if (!jwtUtils.validateJwtToken(token)) {
            // Expired access token: the session is still ended above, so this is a normal logout.
            result.put("message", "User logged out successfully");
            auditService.logEvent(refreshOwner != null ? refreshOwner : "Unknown", "LOGOUT_SUCCESS", true, request, "Access token already expired", 200,request.getMethod());
            return ResponseEntity.ok(result);
        }

        String username = jwtUtils.getUserNameFromJwtToken(token);
        Instant expiry = jwtUtils.getExpirationDateFromJwtToken(token).toInstant();
        tokenBlacklistService.blacklistToken(token, expiry);
        refreshTokenService.revoke(username);

        auditService.logEvent(username, "LOGOUT_SUCCESS", true, request, "User logged out", 200,request.getMethod());

        result.put("message", "User logged out successfully");
        return ResponseEntity.ok(result);
    }

    private void addRefreshCookie(HttpServletResponse response, HttpServletRequest request, String rawToken) {
        response.addHeader(HttpHeaders.SET_COOKIE, buildRefreshCookie(request, rawToken,
                refreshTokenService.getValidityMs() / 1000).toString());
    }

    private void clearRefreshCookie(HttpServletResponse response, HttpServletRequest request) {
        response.addHeader(HttpHeaders.SET_COOKIE, buildRefreshCookie(request, "", 0).toString());
    }

    private ResponseCookie buildRefreshCookie(HttpServletRequest request, String value, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)                                   // JavaScript (and so XSS) cannot read it
                .secure(refreshCookieSecure)
                .sameSite(refreshCookieSameSite)
                .path(request.getContextPath() + "/api/auth")     // only sent to the auth endpoints
                .maxAge(maxAgeSeconds)
                .build();
    }
}

