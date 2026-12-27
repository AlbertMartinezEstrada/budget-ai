package com.budgetai.backend.service;

/**
 * El que cap a les columnes de text de la base de dades.
 *
 * Un nom massa llarg el rebutjava PostgreSQL, i a la pantalla arribava «La base
 * de dades no ho permet… Error intern» sense dir què calia escurçar.
 */
public final class InputLimits {

    /** Comptes i categories. */
    public static final int SHORT_NAME = 100;
    /** Metes, deutes i recurrents. */
    public static final int NAME = 150;
    /** Empreses i patrons de les regles. */
    public static final int LONG_NAME = 255;

    private InputLimits() {
    }

    public static void requireNameFits(String name, int maximum) {
        requireFits("common.name-too-long", name, maximum);
    }

    /** @param messageKey un text amb {max} i {length} */
    public static void requireFits(String messageKey, String text, int maximum) {
        if (text != null && text.length() > maximum) {
            throw new InvalidInputException(messageKey, "max", maximum, "length", text.length());
        }
    }
}
