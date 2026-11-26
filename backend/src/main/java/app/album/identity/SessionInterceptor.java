package app.album.identity;

import app.album.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Bearer-session check for owner endpoints. Plain interceptor, so no Spring Security dependency yet. */
@Component
public class SessionInterceptor implements HandlerInterceptor {
    public static final String USER_ATTR = "app.userId";
    public static final String TOKEN_ATTR = "app.token";

    private final AuthService auth;

    public SessionInterceptor(AuthService auth) { this.auth = auth; }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw unauthorized();
        String token = header.substring(7).trim();
        UUID user = auth.userForToken(token).orElseThrow(SessionInterceptor::unauthorized);
        req.setAttribute(USER_ATTR, user);
        req.setAttribute(TOKEN_ATTR, token);
        return true;
    }

    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "Login required");
    }

    @Configuration
    static class Registration implements WebMvcConfigurer {
        private final SessionInterceptor interceptor;
        Registration(SessionInterceptor interceptor) { this.interceptor = interceptor; }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(interceptor).addPathPatterns("/api/v1/me", "/api/v1/me/**", "/api/v1/auth/logout", "/api/v1/albums/**");
        }
    }
}
