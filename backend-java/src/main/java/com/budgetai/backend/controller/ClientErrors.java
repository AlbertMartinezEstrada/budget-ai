package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.UUID;

/**
 * Quin missatge d'error pot arribar al navegador.
 *
 * Les validacions pròpies es llancen com a IllegalArgumentException o
 * IllegalStateException amb un text pensat per a l'usuari ("Data il·legible al
 * CSV", "Un cost fix ha d'anar a una subcategoria fixa"), i aquest sí que ha
 * d'arribar, en l'idioma de la petició: sense ell, la pantalla només diu
 * "Error 500".
 *
 * Qualsevol altra excepció porta el text intern de Java, Hibernate o el driver
 * de PostgreSQL: noms de taules, consultes, classes. Això es queda al log del
 * backend i al navegador li arriba un missatge genèric. Abans uns quants
 * catch (Exception) el retornaven tal qual.
 */
final class ClientErrors {

    private static final Logger LOGGER = LoggerFactory.getLogger(ClientErrors.class);

    // Els codis d'error de PostgreSQL (SQLSTATE).
    private static final String TEXT_TOO_LONG = "22001";
    private static final String NUMBER_TOO_LARGE = "22003";

    private ClientErrors() {
    }

    /**
     * Missatge per al navegador; si no és per a l'usuari, l'error sencer va al log.
     *
     * Un error intern porta una referència curta que surt tant al missatge com
     * al log. Sense ella, "el detall és al log" obligava a endevinar quina de
     * les línies d'error era la d'aquell moment.
     *
     * Un error per a l'usuari també s'apunta, en una línia d'avís: el mateix
     * missatge que ha vist i, si en té, la causa tècnica (la de commons-csv,
     * la del parser de dates). Abans no deixava cap rastre, i davant d'un "no
     * m'ho importa" el log no deia res.
     */
    static String messageFor(Exception exception, String context) {
        if (isForTheUser(exception) && exception.getMessage() != null) {
            LOGGER.warn("{}: {}{}", context, exception.getMessage(), causeOf(exception));
            return Messages.forUser(exception);
        }
        String limit = databaseLimit(exception);
        if (limit != null) {
            LOGGER.warn("{}: {}{}", context, limit, causeOf(exception));
            return limit;
        }
        String reference = UUID.randomUUID().toString().substring(0, 8);
        LOGGER.error("{}: error inesperat [ref {}]", context, reference, exception);
        return Messages.get("errors.internal", "reference", reference);
    }

    /**
     * Un text o un import que no cap a la seva columna: què s'ha de corregir, o
     * null si és una altra cosa. Els noms ja es comproven abans, amb
     * InputLimits; això és per a la resta de camps.
     */
    static String databaseLimit(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException databaseError) {
                if (TEXT_TOO_LONG.equals(databaseError.getSQLState())) return Messages.get("errors.text-too-long");
                if (NUMBER_TOO_LARGE.equals(databaseError.getSQLState())) return Messages.get("errors.amount-too-large");
            }
            if (cause.getCause() == cause) break;
        }
        return null;
    }

    /** " (causa: CSVException: Invalid character…)", o res si no en té. */
    private static String causeOf(Exception exception) {
        Throwable root = exception.getCause();
        if (root == null) return "";
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return " (causa: " + root.getClass().getSimpleName() + ": " + root.getMessage() + ")";
    }

    static boolean isForTheUser(Exception exception) {
        return exception instanceof IllegalArgumentException || exception instanceof IllegalStateException;
    }
}
