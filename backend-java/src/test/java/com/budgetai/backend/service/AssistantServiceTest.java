package com.budgetai.backend.service;

import com.budgetai.backend.support.FakeChatModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L'assistent, amb un model de xat fals: el CI no ha de cridar Google ni
 * necessitar cap clau.
 */
class AssistantServiceTest {

    @Test
    @DisplayName("Amb model, torna el que respon i li fa la pregunta de comprovació")
    void answersWithTheModel() {
        FakeChatModel model = FakeChatModel.answering("funciona");

        assertThat(new AssistantService(FakeChatModel.provide(model)).checkConnection()).contains("funciona");
        assertThat(model.prompts()).hasSize(1);
        assertThat(model.prompts().get(0).getContents()).contains("Respon només amb la paraula: funciona");
    }

    @Test
    @DisplayName("Sense model (sense clau de Gemini) torna buit en lloc de petar")
    void emptyWithoutModel() {
        assertThat(new AssistantService(FakeChatModel.provide(null)).checkConnection()).isEmpty();
    }
}
