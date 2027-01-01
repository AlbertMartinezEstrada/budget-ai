package com.budgetai.backend.bank;

import com.budgetai.backend.service.ConflictException;

/** El banc, o Enable Banking, no ha pogut respondre. */
public class BankServiceException extends ConflictException {

    /** Què pot fer-hi l'usuari: esperar, tornar a autoritzar, o mirar el detall. */
    public enum Reason { LIMIT, EXPIRED, FAILED }

    private final Reason reason;

    public BankServiceException(Reason reason, String key, Object... namesAndValues) {
        super(key, namesAndValues);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
