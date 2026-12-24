package dev.tkachuk.adnet.campaigns;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Finds out who is calling from the header {@code Authorization: Bearer <key>}. What they may do is decided later. */
final class ApiKeyFilter extends OncePerRequestFilter {

    private static final String SCHEME = "Bearer ";

    private final AdvertiserRepository advertisers;
    private final ServiceSettings settings;

    ApiKeyFilter(AdvertiserRepository advertisers, ServiceSettings settings) {
        this.advertisers = advertisers;
        this.settings = settings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(SCHEME)) {
            Authentication caller = identify(new ApiKey(header.substring(SCHEME.length())));
            if (caller != null) {
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(caller);
                SecurityContextHolder.setContext(context);
            }
        }
        chain.doFilter(request, response);
    }

    private @Nullable Authentication identify(ApiKey key) {
        if (key.matches(settings.loanKey())) {
            return caller("ad server", Role.AD_SERVER);
        }
        if (key.matches(settings.adminKey())) {
            return caller("operator", Role.OPERATOR);
        }
        return advertisers
                .findByKey(key)
                .map(advertiser -> caller(advertiser, Role.ADVERTISER))
                .orElse(null);
    }

    private static Authentication caller(Object who, Role role) {
        return UsernamePasswordAuthenticationToken.authenticated(
                who, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name())));
    }
}
