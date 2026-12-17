package com.booking.engine.platform.config;

import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import com.booking.engine.platform.security.JwtAuthenticationFilter;

/** JWT authentication boundary. Only requires "logged in" at this layer; per-organization role
 * checks (OWNER/ADMIN/STAFF) are enforced by {@link com.booking.engine.platform.security.MembershipGuard}. */
@Configuration
@EnableWebSecurity
public class SecurityConfiguration {
    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    public SecurityConfiguration(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) throws Exception {
        return http
                .cors(cors -> { })
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // Tomcat forwards to /error internally on response.sendError() (thrown
                        // ResponseStatusException, validation failures, etc.) — without this, that
                        // forward is itself blocked by anyRequest().authenticated(), so every non-2xx
                        // response becomes an empty 403 regardless of the status the controller set.
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/api/v1/auth/**", "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/providers", "/api/v1/customers").permitAll()
                        // Stripe's servers call the webhook directly (no JWT); its own signature is
                        // the auth. checkout-config only exposes the publishable key, which is public.
                        .requestMatchers("/api/v1/stripe/**").permitAll()
                        // Read-only storefront data (services, staff, free slots) for the public site.
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/**").permitAll()
                        .requestMatchers("/api/v1/booking-holds/**").hasAnyRole("CUSTOMER", "PROVIDER")
                        // Fine-grained per-organization role checks (OWNER/ADMIN/STAFF) happen in
                        // MembershipGuard, which needs the :organizationId path variable that a
                        // path-based hasRole() rule here cannot see.
                        .anyRequest().authenticated())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    /** Lets the separately hosted frontend (app.cors.allowed-origins) call the API from the
     * browser. Auth is a bearer header, not a cookie, so credentials aren't needed. */
    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins:}") String allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim).filter(origin -> !origin.isEmpty()).toList());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Organization-Id"));
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }
}
