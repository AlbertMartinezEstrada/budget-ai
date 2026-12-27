package com.budgetai.backend.bank;

import com.budgetai.backend.support.FakeEnableBanking;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnableBankingKeyTest {

    @TempDir
    Path directory;

    @Test
    @DisplayName("El token va signat amb la clau i l'identificador surt del nom del fitxer")
    void signsWithTheKey() {
        FakeEnableBanking bank = new FakeEnableBanking();
        Jws<Claims> token = Jwts.parser().verifyWith(bank.keyPair.getPublic()).build()
                .parseSignedClaims(new EnableBankingKey(bank.keyDirectory.toString(), "").token());

        assertThat(token.getHeader().getKeyId()).isEqualTo(FakeEnableBanking.APP_ID);
        assertThat(token.getHeader().getAlgorithm()).isEqualTo("RS256");
        assertThat(token.getPayload().getIssuer()).isEqualTo("enablebanking.com");
        assertThat(token.getPayload().getAudience()).containsExactly("api.enablebanking.com");
    }

    @Test
    @DisplayName("Sense carpeta o sense clau no està configurat, i ho diu")
    void withoutKey() {
        assertThat(new EnableBankingKey(directory.resolve("no-hi-es").toString(), "").isPresent()).isFalse();
        EnableBankingKey key = new EnableBankingKey(directory.toString(), "");
        assertThat(key.isPresent()).isFalse();
        assertThatThrownBy(key::token).hasMessageContaining("Falta la clau");
    }

    @Test
    @DisplayName("Una clau que no es pot llegir no surt al missatge d'error")
    void unreadableKeyIsNotLeaked() throws Exception {
        Files.writeString(directory.resolve("app.pem"), "aixo-no-es-cap-clau");
        assertThatThrownBy(new EnableBankingKey(directory.toString(), "")::token)
                .hasMessageContaining("No es pot llegir").hasMessageNotContaining("aixo-no-es");
    }

    @Test
    @DisplayName("Amb dues claus no se'n tria cap a cegues")
    void severalKeys() throws Exception {
        Files.writeString(directory.resolve("una.pem"), "a");
        Files.writeString(directory.resolve("altra.pem"), "b");
        assertThatThrownBy(new EnableBankingKey(directory.toString(), "")::token).hasMessageContaining("2 fitxers");
    }
}
