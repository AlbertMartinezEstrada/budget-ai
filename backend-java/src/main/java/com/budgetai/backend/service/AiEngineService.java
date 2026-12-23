package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Classifica els moviments d'un extracte amb el model de xat de Spring AI.
 *
 * El model és opcional, com a AssistantService: sense clau de Gemini no n'hi ha
 * cap, i la importació continua sense classificar.
 */
@Service
public class AiEngineService {

    private static final Logger LOG = LoggerFactory.getLogger(AiEngineService.class);

    /** Per sota d'aquesta confiança, la pantalla de revisió demana mirar la categoria. */
    static final double DOUBTFUL_BELOW = 0.6;

    /**
     * El que la IA pot dir d'un moviment. No hi ha ni import ni data a posta:
     * el que no hi és no es pot aplicar per error.
     */
    record TransactionClassification(String companyName, String category, String shortDescription, Double confidence) {}

    private final CategoryHierarchyService hierarchyService;
    private final ObjectProvider<ChatModel> chatModelProvider;

    public AiEngineService(CategoryHierarchyService hierarchyService, ObjectProvider<ChatModel> chatModelProvider) {
        this.hierarchyService = hierarchyService;
        this.chatModelProvider = chatModelProvider;
    }

    public List<Transaction> classifyTransactions(List<Transaction> transactions) {
        if (transactions == null || transactions.isEmpty()) {
            return new ArrayList<>();
        }

        // Sense clau no es pot classificar, però la importació ha de continuar:
        // l'usuari sempre pot assignar les categories a mà a la pantalla de revisió.
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            LOG.warn("Falta GEMINI_API_KEY; s'omet la classificació automàtica.");
            return transactions;
        }

        // Sense categories no hi ha res entre què triar, i demanar-li-ho igualment
        // faria que se les inventés.
        List<String> categories = leafCategoryNames();
        if (categories.isEmpty()) {
            LOG.warn("No hi ha categories; s'omet la classificació automàtica.");
            return transactions;
        }

        String prompt = createPrompt(categories, formatTransactionsForPrompt(transactions));
        applyClassifications(askModel(chatModel, prompt), transactions);
        return transactions;
    }

    private String formatTransactionsForPrompt(List<Transaction> transactions) {
        StringBuilder csv = new StringBuilder();
        // Header
        csv.append("concepte_original, data, Cost\n");
        for (Transaction transaction : transactions) {
            String concept = transaction.getOriginalConcept() != null
                    ? transaction.getOriginalConcept().replace(",", " ")
                    : "";
            csv.append(String.format("%s, %s, %s\n",
                concept,
                transaction.getDate(),
                transaction.getAmount() != null ? transaction.getAmount().toPlainString() : "0.00"));
        }
        return csv.toString();
    }

    /**
     * Categories que la IA pot triar: les fulles de l'arbre, tal com són ara.
     *
     * Abans la llista anava escrita a mà al prompt. Cada categoria nova quedava
     * fora fins que algú se'n recordava d'editar aquest fitxer, i la IA seguia
     * proposant noms que ja no existien —que la pantalla de revisió marca com a
     * desconeguts i obliguen a triar-los un per un—.
     *
     * Només fulles: una transacció assignada a un grup es comptaria dues
     * vegades i el backend ho rebutja en confirmar.
     */
    private List<String> leafCategoryNames() {
        CategoryHierarchyService.Tree tree = hierarchyService.loadTree();

        List<String> names = new ArrayList<>();
        for (Category root : tree.roots()) {
            for (Category leaf : tree.leavesOf(root.getId())) {
                names.add(leaf.getName());
            }
        }
        return names;
    }

    private String createPrompt(List<String> categories, String transactionsList) {
        StringBuilder categoriesText = new StringBuilder();
        for (int position = 0; position < categories.size(); position++) {
            categoriesText.append(position + 1).append(". ").append(categories.get(position)).append('\n');
        }

        return String.format("""
        Ets un assistent financer. Classifica aquests moviments bancaris segons aquestes categories:
        %s

        MOVIMENTS A CLASSIFICAR:
        %s

        INSTRUCCIONS:
        - Una fila per moviment, en el mateix ordre i sense saltar-ne cap.
        - companyName: nom net de l'empresa.
        - category: una de les categories de la llista, copiada exactament.
        - shortDescription: descripció breu.
        - confidence: de 0 a 1, com de segur estàs de la categoria.
        """, categoriesText, transactionsList);
    }

    /** El que proposa el model, o una llista buida si no ha respost res que serveixi. */
    private List<TransactionClassification> askModel(ChatModel chatModel, String prompt) {
        try {
            // entity() afegeix al prompt l'esquema del record i converteix la resposta.
            // Amb user(String) el text es tractaria com una plantilla, i un «{» al
            // concepte d'un moviment tombaria la classificació de tot l'extracte.
            List<TransactionClassification> classifications = ChatClient.create(chatModel)
                    .prompt(new Prompt(prompt))
                    .call()
                    .entity(new ParameterizedTypeReference<>() {});
            return classifications != null ? classifications : List.of();
        } catch (RuntimeException exception) {
            // Ni un model que no respon ni una resposta amb una altra forma han de
            // tombar la importació. Sense la traça: només cal saber per què.
            LOG.warn("La IA no ha pogut classificar ({}); la importació continua sense classificar.",
                    exception.getMessage());
            return List.of();
        }
    }

    /**
     * Aplica a cada moviment el que la IA pot decidir: empresa, categoria i
     * descripció. L'import, la data, el tipus i el hash no es toquen mai.
     */
    private void applyClassifications(List<TransactionClassification> classifications, List<Transaction> transactions) {
        if (classifications.isEmpty()) return;

        // S'aparellen per posició. Si no hi ha exactament una fila per moviment,
        // l'aparellament no és fiable i es descarta la classificació sencera.
        if (classifications.size() != transactions.size() || classifications.contains(null)) {
            LOG.warn("La IA ha retornat {} files per a {} moviments; es descarta la classificació.",
                    classifications.size(), transactions.size());
            return;
        }

        for (int row = 0; row < transactions.size(); row++) {
            TransactionClassification classification = classifications.get(row);
            Transaction transaction = transactions.get(row);
            transaction.setCompanyName(textOr(classification.companyName(), Transaction.UNKNOWN_COMPANY));
            transaction.setCategoryName(textOr(classification.category(), Category.UNCATEGORIZED));
            transaction.setShortDescription(textOr(classification.shortDescription(), ""));
            transaction.setDoubtfulCategory(
                    classification.confidence() != null && classification.confidence() < DOUBTFUL_BELOW);
        }
    }

    private static String textOr(String text, String fallback) {
        return text != null && !text.isBlank() ? text.strip() : fallback;
    }
}
