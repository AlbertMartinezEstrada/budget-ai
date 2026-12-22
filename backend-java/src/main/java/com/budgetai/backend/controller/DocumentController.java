package com.budgetai.backend.controller;

import com.budgetai.backend.controller.AiResponses.Feature;
import com.budgetai.backend.controller.AssistantController.Question;
import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.service.DocumentService;
import com.budgetai.backend.service.DocumentService.DocumentAnswer;
import com.budgetai.backend.service.DocumentService.StoredDocument;
import com.budgetai.backend.service.NotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/** Els documents als quals es pot preguntar. */
@RestController
@RequestMapping("/documents")
public class DocumentController {

    private final DocumentService documents;

    public DocumentController(DocumentService documents) {
        this.documents = documents;
    }

    @GetMapping
    public List<StoredDocument> list() {
        return documents.list();
    }

    @PostMapping
    public StoredDocument upload(@RequestParam("file") MultipartFile file) throws IOException {
        byte[] content = file.getBytes();
        return AiResponses.orError(Feature.DOCUMENTS, () -> documents.store(file.getOriginalFilename(), content));
    }

    /** El nom va com a paràmetre i no a la ruta: hi pot haver barres i accents. */
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestParam("nom") String name) {
        if (!documents.delete(name)) throw new NotFoundException("not-found.document", name);
    }

    @PostMapping("/pregunta")
    public DocumentAnswer ask(@RequestBody Question question) {
        return AiResponses.orError(Feature.DOCUMENTS, () -> documents.answer(question.text(), Messages.current()));
    }
}
