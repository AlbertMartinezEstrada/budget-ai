package com.budgetai.backend.service;

import com.budgetai.backend.service.ExpenseTools.CategoryAmount;
import com.budgetai.backend.service.ExpenseTools.MonthlySpending;
import com.budgetai.backend.support.FakeChatModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * L'assistent, amb un model de xat fals: el CI no ha de cridar Google ni
 * necessitar cap clau.
 */
class AssistantServiceTest {

    private final ExpenseTools expenseTools = mock(ExpenseTools.class);

    private AssistantService assistantWith(ChatModel chatModel) {
        return new AssistantService(FakeChatModel.provide(chatModel), expenseTools);
    }

    @Test
    @DisplayName("Amb model, torna el que respon i li fa la pregunta de comprovació")
    void answersWithTheModel() {
        FakeChatModel model = FakeChatModel.answering("funciona");

        assertThat(assistantWith(model).checkConnection()).contains("funciona");
        assertThat(model.prompts()).hasSize(1);
        assertThat(model.prompts().get(0).getContents()).contains("Respon només amb la paraula: funciona");
    }

    @Test
    @DisplayName("Sense model (sense clau de Gemini) torna buit en lloc de petar")
    void emptyWithoutModel() {
        assertThat(assistantWith(null).checkConnection()).isEmpty();
        assertThat(assistantWith(null).answer("Quant he gastat?", "ca")).isEmpty();
    }

    @Test
    @DisplayName("Si el model demana una eina, s'executa i en rep el resultat abans de respondre")
    void runsTheToolTheModelAsksFor() {
        when(expenseTools.spentByCategory("2026-09", "Restaurants")).thenReturn(new MonthlySpending("2026-09",
                new BigDecimal("84.30"), List.of(new CategoryAmount("Restaurants", new BigDecimal("84.30")))));
        FakeChatModel model = FakeChatModel.askingFor("spentByCategory",
                "{\"month\":\"2026-09\",\"category\":\"Restaurants\"}", "Vas gastar 84,30 €.");

        assertThat(assistantWith(model).answer("Quant vaig gastar en {restaurants} al setembre?", "ca"))
                .contains("Vas gastar 84,30 €.");

        verify(expenseTools).spentByCategory("2026-09", "Restaurants");
        assertThat(model.prompts().get(0).getContents()).contains("{restaurants}");
        assertThat(FakeChatModel.toolResultIn(model.prompts().get(1))).contains("84.30").contains("Restaurants");
    }

    @Test
    @DisplayName("Si una eina falla, el model en rep el motiu i pot corregir-se")
    void toolErrorReachesTheModel() {
        when(expenseTools.spentByCategory(any(), any()))
                .thenThrow(new IllegalArgumentException("No hi ha cap categoria «Bars»"));
        FakeChatModel model = FakeChatModel.askingFor("spentByCategory",
                "{\"month\":\"2026-09\",\"category\":\"Bars\"}", "No tinc cap categoria Bars.");

        assertThat(assistantWith(model).answer("I en bars?", "ca")).contains("No tinc cap categoria Bars.");
        assertThat(FakeChatModel.toolResultIn(model.prompts().get(1))).contains("No hi ha cap categoria «Bars»");
    }

    @Test
    @DisplayName("Un model que no para de demanar eines s'atura, i no gasta sense límit")
    void toolRoundsAreLimited() {
        FakeChatModel model = new FakeChatModel(prompt -> AssistantMessage.builder().content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("crida", "function", "latestTransactions", "{\"count\":1}")))
                .build());

        assertThatThrownBy(() -> assistantWith(model).answer("Fes voltes", "ca")).isInstanceOf(IllegalStateException.class);
        assertThat(model.prompts()).hasSize(ModelCalls.MAX_TOOL_ROUNDS + 1);
    }

    @Test
    @DisplayName("La resposta té un límit de tokens, sense perdre el model configurat")
    void answersHaveATokenLimit() {
        FakeChatModel model = FakeChatModel.answering("hola");

        assistantWith(model).answer("Quant he gastat?", "ca");

        assertThat(model.prompts().get(0).getOptions().getMaxTokens()).isEqualTo(ModelCalls.ANSWER_TOKENS);
        assertThat(model.prompts().get(0).getOptions().getModel()).isEqualTo("model-fals");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("Una pregunta buida es rebutja sense cridar el model")
    void emptyQuestionIsRejected(String question) {
        FakeChatModel model = FakeChatModel.answering("hola");

        assertThatThrownBy(() -> assistantWith(model).answer(question, "ca")).isInstanceOf(InvalidInputException.class);
        assertThat(model.prompts()).isEmpty();
    }

    @Test
    @DisplayName("Una pregunta massa llarga es rebutja sense cridar el model")
    void tooLongQuestionIsRejected() {
        FakeChatModel model = FakeChatModel.answering("hola");

        assertThat(assistantWith(model).answer("a".repeat(500), "ca")).contains("hola");
        assertThatThrownBy(() -> assistantWith(model).answer("a".repeat(501), "ca"))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("500");
        assertThat(model.prompts()).hasSize(1);
    }

    @Test
    @DisplayName("Les instruccions porten la data d'avui i l'idioma de la pantalla")
    void instructionsCarryDateAndLanguage() {
        LocalDate today = LocalDate.of(2026, 11, 20);

        assertThat(AssistantService.instructions(today, "es")).contains("2026-11-20", "Respon en castellà");
        assertThat(AssistantService.instructions(today, "pt")).contains("Respon en portuguès de Portugal");
        assertThat(AssistantService.instructions(today, "fr")).contains("Respon en català");
    }
}
