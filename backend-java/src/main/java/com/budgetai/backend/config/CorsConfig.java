package com.budgetai.backend.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

/**
 * Configuració de CORS en un sol lloc.
 *
 * Abans cada controller portava @CrossOrigin(origins = "*"), o sigui que
 * qualsevol pàgina oberta al navegador podia llegir i esborrar les dades
 * financeres mentre el backend estigués aixecat. Ara la llista d'orígens
 * permesos es configura amb la propietat "app.cors.allowed-origins" i per
 * defecte només accepta el frontend en local.
 */
@Configuration
public class CorsConfig {

    @Value("${app.cors.allowed-origins}")
    private List<String> allowedOrigins;

    @Value("${app.assistant.allowed-origins}")
    private List<String> assistantOrigins;

    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Content-Type", "Accept", "Origin"));
        // La sessió viatja en una cookie, i el frontend és a un altre port:
        // sense això el navegador no l'enviaria. Exigeix una llista d'orígens
        // concreta —amb "*" el navegador ho rebutja—, cosa que ja es compleix.
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);

        CorsConfiguration assistant = assistantOnly();
        return new CorsFilter(request -> isForTheAssistant(request) ? assistant : source.getCorsConfiguration(request));
    }

    /**
     * Les webs que poden preguntar a l'assistent amb ASSISTANT_TOKEN, i res més.
     *
     * No van a CORS_ALLOWED_ORIGINS: allà es permeten les cookies a tota l'API.
     * Un altre port del mateix ordinador compta com el mateix lloc, així que la
     * cookie hi viatja, i un script d'aquella web podria llegir i esborrar els
     * moviments.
     */
    private CorsConfiguration assistantOnly() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(assistantOrigins);
        config.setAllowedMethods(List.of("POST"));
        config.setAllowedHeaders(List.of("Content-Type", "Accept", "Accept-Language", "Authorization"));
        config.setMaxAge(3600L);
        return config;
    }

    private boolean isForTheAssistant(HttpServletRequest request) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        return "/asistente".equals(request.getRequestURI()) && origin != null
                && assistantOrigins.contains(origin) && !allowedOrigins.contains(origin);
    }
}
