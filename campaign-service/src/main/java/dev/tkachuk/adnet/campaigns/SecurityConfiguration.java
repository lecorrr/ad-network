package dev.tkachuk.adnet.campaigns;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import tools.jackson.databind.json.JsonMapper;

/** Who may call what. An address that is not listed is closed to everybody. */
@Configuration
class SecurityConfiguration {

    private final JsonMapper json;

    SecurityConfiguration(JsonMapper json) {
        this.json = json;
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, AdvertiserRepository advertisers, ServiceSettings settings) {
        return http.csrf(AbstractHttpConfigurer::disable) // The key is in a header, which no browser adds by itself.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(rules -> rules.dispatcherTypeMatchers(DispatcherType.ERROR)
                        .permitAll()
                        // They exist only on the port for the operator.
                        .requestMatchers(EndpointRequest.toAnyEndpoint())
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/v1/advertisers")
                        .hasRole(Role.OPERATOR.name())
                        .requestMatchers("/v1/campaigns", "/v1/campaigns/**")
                        .hasRole(Role.ADVERTISER.name())
                        .requestMatchers("/internal/**")
                        .hasRole(Role.AD_SERVER.name())
                        .anyRequest()
                        .denyAll())
                .addFilterBefore(new ApiKeyFilter(advertisers, settings), AuthorizationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, e) ->
                                answer(response, HttpStatus.UNAUTHORIZED, "this address needs a valid key"))
                        .accessDeniedHandler((request, response, e) ->
                                answer(response, HttpStatus.FORBIDDEN, "this key does not open this address")))
                .build();
    }

    /** The controllers are not reached, so {@link Problems} does not see these two. */
    private void answer(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), ProblemDetail.forStatusAndDetail(status, detail));
    }
}
