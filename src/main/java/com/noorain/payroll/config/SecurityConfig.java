package com.noorain.payroll.config;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.noorain.payroll.dto.ApiResponse;
import com.noorain.payroll.repository.UserAccountRepository;

import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

        private final JwtAuthenticationFilter jwtFilter;
        private final ObjectMapper objectMapper;

        @Bean
        public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
                return http
                                .cors(Customizer.withDefaults())
                                .csrf(AbstractHttpConfigurer::disable)
                                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                                .exceptionHandling(ex -> ex
                                                .authenticationEntryPoint((req, res, authEx) -> {
                                                        res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                                                        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                                                        res.getWriter().write(objectMapper.writeValueAsString(
                                                                        ApiResponse.error(
                                                                                        "Unauthorized: valid JWT token required.")));
                                                })
                                                .accessDeniedHandler((req, res, deniedEx) -> {
                                                        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
                                                        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                                                        res.getWriter().write(objectMapper.writeValueAsString(
                                                                        ApiResponse.error(
                                                                                        "Forbidden: HR_ADMIN role required for this action.")));
                                                }))
                                .authorizeHttpRequests(auth -> auth
                                                .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC)
                                                .permitAll()
                                                .requestMatchers(
                                                                "/",
                                                                "/v1/auth/register",
                                                                "/v1/auth/login",
                                                                "/actuator/health",
                                                                "/actuator/health/liveness",
                                                                "/actuator/health/readiness",
                                                                "/actuator/info",
                                                                "/swagger-ui/**",
                                                                "/swagger-ui.html",
                                                                "/v3/api-docs/**")
                                                .permitAll()
                                                .requestMatchers("/actuator/**").hasRole("HR_ADMIN")
                                                .requestMatchers("/v1/admin/**").hasRole("HR_ADMIN")
                                                .requestMatchers(HttpMethod.POST, "/v1/payroll/upload")
                                                .hasRole("HR_ADMIN")
                                                .requestMatchers(HttpMethod.POST, "/v1/payroll/jobs/*/retry")
                                                .hasRole("HR_ADMIN")
                                                .requestMatchers(HttpMethod.POST, "/v1/payroll/jobs/*/approve")
                                                .hasRole("HR_ADMIN")
                                                .requestMatchers(HttpMethod.POST, "/v1/payroll/jobs/*/void")
                                                .hasRole("HR_ADMIN")
                                                .requestMatchers(HttpMethod.POST, "/v1/payroll/jobs/*/cancel")
                                                .hasRole("HR_ADMIN")
                                                .requestMatchers("/v1/payroll/**")
                                                .hasAnyRole("HR_ADMIN", "FINANCE_VIEWER")
                                                .requestMatchers("/v1/notifications/**")
                                                .hasAnyRole("HR_ADMIN", "FINANCE_VIEWER")
                                                .anyRequest().authenticated())
                                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                                .build();
        }

        @Bean
        public UserDetailsService userDetailsService(UserAccountRepository userRepo) {
                return username -> userRepo.findByEmailIgnoreCase(username)
                                .map(account -> User.withUsername(account.getEmail())
                                                .password(account.getPasswordHash())
                                                .roles(account.getRole().name())
                                                .build())
                                .orElseThrow(() -> new UsernameNotFoundException("User not found: " + username));
        }

        @Bean
        public PasswordEncoder passwordEncoder() {
                return new BCryptPasswordEncoder();
        }

        @Bean
        public CorsConfigurationSource corsConfigurationSource(
                        @Value("${payroll.cors.allowed-origins:http://localhost:5173,http://localhost:3000}") String allowedOriginsCsv) {
                List<String> allowedOrigins = java.util.Arrays.stream(allowedOriginsCsv.split(","))
                                .map(String::trim)
                                .filter(s -> !s.isEmpty())
                                .toList();
                CorsConfiguration config = new CorsConfiguration();
                config.setAllowedOrigins(allowedOrigins);
                config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
                config.setAllowedHeaders(List.of("*"));
                config.setAllowCredentials(true);
                UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
                source.registerCorsConfiguration("/**", config);
                return source;
        }
}
