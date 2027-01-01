package com.budgetai.backend.bank;

import com.budgetai.backend.service.ConflictException;
import io.jsonwebtoken.Jwts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.stream.Stream;

/**
 * La clau privada d'Enable Banking i els tokens que signa.
 *
 * És el fitxer .pem que baixa el navegador en registrar l'aplicació, amb
 * l'identificador de l'aplicació com a nom. Es llegeix cada vegada: posar-la o
 * canviar-la no demana reiniciar.
 */
@Component
public class EnableBankingKey {

    private static final String EXTENSION = ".pem";
    private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(10);

    private final Path directory;
    private final String configuredAppId;

    public EnableBankingKey(@Value("${app.banks.key-directory}") String directory,
                            @Value("${app.banks.app-id}") String configuredAppId) {
        this.directory = Path.of(directory);
        this.configuredAppId = configuredAppId.strip();
    }

    public boolean isPresent() {
        return !keyFiles().isEmpty();
    }

    /** El token de cada petició: signat amb la clau, que no surt mai d'aquí. */
    // single() és obsolet perquè la llista és el format nou; Enable Banking demana un text.
    @SuppressWarnings("deprecation")
    public String token() {
        List<Path> files = keyFiles();
        if (files.isEmpty()) throw new ConflictException("banks.not-configured");
        if (files.size() > 1) throw new ConflictException("banks.several-keys", "count", files.size());
        Path file = files.getFirst();
        String fileName = file.getFileName().toString();
        String appId = configuredAppId.isEmpty()
                ? fileName.substring(0, fileName.length() - EXTENSION.length()) : configuredAppId;
        Instant now = Instant.now();
        return Jwts.builder()
                .header().type("JWT").keyId(appId).and()
                .issuer("enablebanking.com")
                .audience().single("api.enablebanking.com")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(TOKEN_LIFETIME)))
                .signWith(read(file), Jwts.SIG.RS256)
                .compact();
    }

    private List<Path> keyFiles() {
        if (!Files.isDirectory(directory)) return List.of();
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(EXTENSION)).sorted().toList();
        } catch (IOException exception) {
            throw new ConflictException("banks.key-unreadable");
        }
    }

    private static PrivateKey read(Path file) {
        try {
            String encoded = Files.readString(file)
                    .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)));
        } catch (IOException | GeneralSecurityException | IllegalArgumentException exception) {
            // Sense la causa: el missatge d'un error de format podria portar un tros de la clau.
            throw new ConflictException("banks.key-unreadable");
        }
    }
}
