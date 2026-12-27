package com.budgetai.backend.security;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * El servidor MCP té la seva cadena, amb el seu token: la cookie de la sessió
     * no hi val, i el token d'aquí no val per a la resta de l'API.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain mcpFilterChain(HttpSecurity http,
                                              @Value("${app.mcp.token}") String mcpToken) throws Exception {
        return http
                .securityMatcher("/mcp", "/mcp/**")
                .cors(cors -> {})
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorization -> authorization
                        // La resposta s'envia a trossos: quan acaba, el servidor hi torna a
                        // passar internament, i el token ja s'ha mirat a l'entrada.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .anyRequest().hasRole("MCP"))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .addFilterBefore(new BearerTokenFilter(mcpToken, "MCP_TOKEN", "MCP"), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    /**
     * Preguntar a l'assistent des d'una altra web (un widget de Liferay), amb el
     * seu token. La cookie és SameSite=Strict i no hi viatja, i obrir-hi la sessió
     * donaria tota l'API.
     *
     * Només POST /asistente, i només si la petició porta Authorization: la
     * pantalla de l'assistent, amb la seva cookie, segueix per la cadena normal.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain assistantTokenFilterChain(HttpSecurity http,
                                                         @Value("${app.assistant.token}") String assistantToken) throws Exception {
        return http
                .securityMatcher(request -> HttpMethod.POST.matches(request.getMethod())
                        && "/asistente".equals(request.getRequestURI())
                        && request.getHeader(HttpHeaders.AUTHORIZATION) != null)
                .cors(cors -> {})
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorization -> authorization
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().hasRole("ASSISTANT"))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .addFilterBefore(new BearerTokenFilter(assistantToken, "ASSISTANT_TOKEN", "ASSISTANT"),
                        UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            // El CORS el configura CorsConfig; aquí només s'activa perquè la
            // cadena de seguretat el respecti.
            .cors(cors -> {})

            // Sense estat: la sessió és el token de la cookie, no una sessió
            // del servidor. La protecció CSRF de Spring no aplica; el que
            // protegeix aquí és SameSite=Strict a la cookie.
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

            .authorizeHttpRequests(authorization -> authorization
                    // Les preflight de CORS no porten cookie i han de passar.
                    .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                    // Quan una petició peta, Spring la reenvia internament a
                    // /error. Aquest reenviament tornava a passar per aquí i,
                    // com que /error no és a la llista, sortia un 401 en comptes
                    // del 500 amb el motiu. El frontend tracta qualsevol 401 com
                    // a sessió caducada, així que un error en desar una
                    // importació et tirava a la pantalla d'entrada com si
                    // haguessis perdut la sessió.
                    //
                    // Només s'obre el reenviament intern (dispatcher ERROR), no
                    // /error com a URL: una petició de fora hi segueix necessitant
                    // sessió.
                    .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                    // Iniciar i tancar sessió són els únics punts oberts.
                    .requestMatchers("/auth/login", "/auth/logout").permitAll()
                    // Tota la resta de l'API queda tancada. Abans qualsevol
                    // que arribés al port 8000 tenia accés complet a les
                    // dades financeres.
                    .anyRequest().authenticated())

            // Sense aquesta línia, Spring respondria amb una redirecció al
            // formulari de login, que per a una API vol dir que el frontend
            // rebria un 200 amb HTML en comptes d'un 401.
            .exceptionHandling(exceptions -> exceptions
                    .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))

            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
