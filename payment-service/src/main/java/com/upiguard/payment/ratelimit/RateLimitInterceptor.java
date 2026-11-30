package com.upiguard.payment.ratelimit;

import com.upiguard.payment.ratelimit.RateLimitProperties.Limit;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.concurrent.TimeUnit;

/**
 * Runs after Spring Security, so the caller is already known: authenticated calls are limited per user
 * (the JWT subject), anonymous ones per client IP. Each request counts against the first matching rule only.
 */
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final AntPathMatcher PATHS = new AntPathMatcher();

    private final RateLimiter limiter;
    private final RateLimitProperties props;

    public RateLimitInterceptor(RateLimiter limiter, RateLimitProperties props) {
        this.limiter = limiter;
        this.props = props;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String rule = ruleFor(request.getMethod(), request.getRequestURI());
        Limit limit = switch (rule) {
            case "login" -> props.login();
            case "register" -> props.register();
            case "money" -> props.money();
            case "reports" -> props.reports();
            default -> props.api();
        };
        long waitNanos = limiter.tryAcquire(rule, callerOf(request), limit);
        if (waitNanos > 0) {
            // Round up so a client that waits exactly Retry-After seconds is let through.
            throw new TooManyRequestsException(Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos + 999_999_999)));
        }
        return true;
    }

    static String ruleFor(String method, String path) {
        if (!"POST".equals(method)) return "api";
        if (path.equals("/api/auth/login")) return "login";
        if (path.equals("/api/auth/register")) return "register";
        if (path.equals("/api/transfers") || path.equals("/api/wallet/topup")) return "money";
        // Reports call a paid LLM API; ring scans read 72 hours of payments.
        if (PATHS.match("/api/admin/cases/*/report", path) || path.equals("/api/admin/rings/scan")) return "reports";
        return "api";
    }

    /**
     * The client IP comes from getRemoteAddr(). Behind nginx, Tomcat's RemoteIpValve
     * (server.forward-headers-strategy=native) replaces it with X-Forwarded-For, but only when the
     * request arrived from a trusted internal proxy, so a client cannot pick its own IP with that header.
     */
    private static String callerOf(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
            return "user:" + auth.getName();
        }
        return "ip:" + request.getRemoteAddr();
    }
}
