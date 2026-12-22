/**
 * Per a una vista que torna a carregar en canviar un selector: només val la
 * resposta de l'última càrrega. Triar l'any i tot seguit el mes en llança
 * dues, i si la primera responia després, la pantalla ensenyava les xifres
 * d'un altre mes sense dir-ho.
 *
 *     const startRequest = latestRequest();
 *     const isLatest = startRequest();
 *     const data = await getData();
 *     if (!isLatest()) return;
 */
export function latestRequest() {
    let lastStarted = 0;
    return () => {
        const request = ++lastStarted;
        return () => request === lastStarted;
    };
}
