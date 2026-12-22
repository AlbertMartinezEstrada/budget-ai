package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.service.AssistantService;
import com.budgetai.backend.service.CategoryProposalService;
import com.budgetai.backend.service.CategoryProposalService.Approval;
import com.budgetai.backend.service.CategoryProposalService.Proposal;
import com.budgetai.backend.service.CategoryProposalService.Result;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * L'assistent. Com la resta de l'API, només amb la sessió iniciada
 * (SecurityConfig): no cal fer res aquí.
 */
@RestController
public class AssistantController {

    private final AssistantService assistant;
    private final CategoryProposalService proposals;

    public AssistantController(AssistantService assistant, CategoryProposalService proposals) {
        this.assistant = assistant;
        this.proposals = proposals;
    }

    public record Question(@JsonProperty("pregunta") String text) {}

    public record Answer(@JsonProperty("resposta") String text) {}

    /** Comprova que Gemini respon. */
    @GetMapping("/ia/prova")
    public Answer check() {
        return new Answer(AiResponses.orError(AiResponses.Feature.ASSISTANT, assistant::checkConnection));
    }

    /** Una pregunta sobre les despeses, resposta en l'idioma de la pantalla. */
    @PostMapping("/asistente")
    public Answer ask(@RequestBody Question question) {
        return new Answer(AiResponses.orError(AiResponses.Feature.ASSISTANT,
                () -> assistant.answer(question.text(), Messages.current())));
    }

    /** Categories per als moviments que no en tenen. No desa res. */
    @PostMapping("/asistente/propostes")
    public List<Proposal> propose() {
        return AiResponses.orError(AiResponses.Feature.ASSISTANT, () -> proposals.propose(Messages.current()));
    }

    /** Desa les propostes aprovades, i només aquestes. Ja no hi intervé el model. */
    @PostMapping("/asistente/propostes/confirmar")
    public Result confirm(@RequestBody List<Approval> approvals) {
        return proposals.confirm(approvals);
    }
}
