package app.album.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    public record OtpRequest(@NotBlank String phone, boolean attestAdult) {}
    public record OtpVerify(@NotBlank String phone, @NotBlank String code) {}
    public record SessionResponse(String token, Instant expiresAt) {}

    private final AuthService auth;

    public AuthController(AuthService auth) { this.auth = auth; }

    @PostMapping("/auth/otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void request(@Valid @RequestBody OtpRequest body) {
        auth.requestOtp(body.phone(), body.attestAdult());
    }

    @PostMapping("/auth/otp/verify")
    public SessionResponse verify(@Valid @RequestBody OtpVerify body, HttpServletRequest req) {
        AuthService.Session s = auth.verifyOtp(body.phone(), body.code(), req.getRemoteAddr());
        return new SessionResponse(s.token(), s.expiresAt());
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest req) {
        auth.logout((String) req.getAttribute(SessionInterceptor.TOKEN_ATTR));
    }

    @GetMapping("/me")
    public Map<String, Object> me(HttpServletRequest req) {
        return Map.of("userId", req.getAttribute(SessionInterceptor.USER_ATTR).toString());
    }
}
