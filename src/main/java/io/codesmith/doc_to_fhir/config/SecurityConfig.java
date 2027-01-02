package io.codesmith.doc_to_fhir.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    private static final String[] PUBLIC_PATHS = {
            "/",
            "/index.html",
            "/styles.css",
            "/app.js",
            "/favicon.ico",
            "/actuator/health/**",
            "/actuator/info",
            "/actuator/prometheus"
    };

    private static final String[] WRITE_AUTHORITIES = {
            "SCOPE_extractions:write", "ROLE_INTAKE", "ROLE_ADMIN"
    };
    private static final String[] REVIEW_AUTHORITIES = {
            "SCOPE_extractions:review", "ROLE_REVIEWER", "ROLE_ADMIN"
    };
    private static final String[] READ_AUTHORITIES = {
            "SCOPE_extractions:read", "SCOPE_extractions:write", "SCOPE_extractions:review",
            "ROLE_INTAKE", "ROLE_REVIEWER", "ROLE_AUDITOR", "ROLE_ADMIN"
    };

    @Bean
    @ConditionalOnProperty(name = "doc-to-fhir.security.enabled", havingValue = "true", matchIfMissing = true)
    SecurityFilterChain jwtSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/extractions/*/review").hasAnyAuthority(REVIEW_AUTHORITIES)
                        .requestMatchers(HttpMethod.GET, "/api/v1/extractions/*/events").hasAnyAuthority(REVIEW_AUTHORITIES)
                        .requestMatchers(HttpMethod.POST, "/api/v1/extractions", "/api/v1/extractions/*/retry").hasAnyAuthority(WRITE_AUTHORITIES)
                        .requestMatchers(HttpMethod.GET, "/api/v1/extractions/**").hasAnyAuthority(READ_AUTHORITIES)
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "doc-to-fhir.security.enabled", havingValue = "false")
    SecurityFilterChain localDevSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }
}
