/**
 * El que torna el banc després d'autoritzar la connexió, a l'adreça:
 * https://…/?code=…&state=… o bé ?error=… si s'ha cancel·lat.
 *
 * Enable Banking només admet adreces https. A casa l'aplicació no en té, i el
 * navegador ensenya un error en tornar: llavors l'adreça es copia i s'enganxa.
 *
 * @param address l'adreça sencera, o només el tros que comença amb «?»
 * @return {{code: string, state: string}|{error: string}|null} null si no és cap tornada del banc
 */
export function parseBankReturn(address) {
    const text = String(address ?? '').trim();
    const start = text.indexOf('?');
    if (start < 0) return null;
    const values = new URLSearchParams(text.slice(start + 1).split('#')[0]);
    const code = values.get('code');
    const state = values.get('state');
    if (!state) return null;
    if (code) return { code, state };
    const error = values.get('error');
    return error ? { error } : null;
}

/** El que demana atenció als bancs connectats: moviments per revisar i permisos caducats. */
export function bankWarnings(connections) {
    const accounts = connections.flatMap(connection => connection.comptes);
    return {
        pending: accounts.reduce((sum, account) => sum + (account.account_id ? Number(account.per_revisar) || 0 : 0), 0),
        expired: connections.filter(connection => connection.caducada).map(connection => connection.banc)
    };
}
