package com.tatalance.agent;

import com.tatalance.activity.ActivityLogger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;

import java.time.Clock;

import static com.tatalance.agent.AgentScopes.*;

/**
 * Separate security surface for agents (Objective 2): /api/agent/** accepts only API keys.
 * No session, no HTTP Basic, no form login, no CSRF. Browser routes never accept API keys,
 * because the main chain in {@code SecurityConfig} has no bearer support.
 */
@Configuration
public class AgentSecurityConfig {

    @Bean
    public AgentRateLimiter agentRateLimiter(@Value("${app.agent.rate-limit-per-minute:120}") int perMinute) {
        return new AgentRateLimiter(perMinute, Clock.systemUTC());
    }

    @Bean
    public RequestSignatureVerifier requestSignatureVerifier() {
        return new RequestSignatureVerifier(Clock.systemUTC());
    }

    @Bean
    @Order(1)
    public SecurityFilterChain agentFilterChain(HttpSecurity http, ApiKeyService keys, AgentRateLimiter limiter,
                                                RequestSignatureVerifier signatures, ActivityLogger activityLog,
                                                @Value("${app.agent.require-signature:false}") boolean requireSignature)
            throws Exception {
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter(keys, limiter, signatures, requireSignature, activityLog);
        http
            .securityMatcher("/api/agent/**")
            .csrf(c -> c.disable())
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable())
            .logout(l -> l.disable())
            .requestCache(r -> r.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
            .addFilterBefore(filter, AnonymousAuthenticationFilter.class)
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> json(res, 401, "API key required"))
                .accessDeniedHandler((req, res, ex) -> json(res, 403, "API key lacks the scope for this call")))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/agent/tasks/**", "/api/agent/tasks").hasAuthority(authority(TASKS_RW))
                .requestMatchers(HttpMethod.GET, "/api/agent/tools/clients/**", "/api/agent/tools/clients").hasAuthority(authority(CLIENTS_READ))
                .requestMatchers(HttpMethod.GET, "/api/agent/tools/rides/**", "/api/agent/tools/rides").hasAuthority(authority(RIDES_READ))
                .requestMatchers(HttpMethod.POST, "/api/agent/tools/rides/**", "/api/agent/tools/rides").hasAuthority(authority(RIDES_WRITE))
                .requestMatchers(HttpMethod.POST, "/api/agent/tools/invoices/propose").hasAuthority(authority(INVOICES_PROPOSE))
                .requestMatchers(HttpMethod.GET, "/api/agent/tools/invoices/**").hasAuthority(authority(INVOICES_READ))
                .requestMatchers(HttpMethod.GET, "/api/agent/tools/stats").hasAuthority(authority(STATS_READ))
                .requestMatchers(HttpMethod.GET, "/api/agent/tools/mail/**").hasAuthority(authority(MAIL_READ))
                .requestMatchers(HttpMethod.POST, "/api/agent/tools/mail/**").hasAuthority(authority(MAIL_DRAFT))
                .requestMatchers("/api/agent/tools/docs/**").hasAuthority(authority(DOCS_WRITE))
                .requestMatchers("/api/agent/approvals/**", "/api/agent/approvals").hasAuthority(authority(APPROVALS_WRITE))
                .requestMatchers("/api/agent/whoami").authenticated()
                .anyRequest().denyAll());
        return http.build();
    }

    private static void json(jakarta.servlet.http.HttpServletResponse res, int status, String msg) throws java.io.IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write("{\"error\":\"" + msg + "\"}");
    }
}
