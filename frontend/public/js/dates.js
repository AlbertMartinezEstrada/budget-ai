/**
 * Un dia en el format que espera un <input type="date">, en l'hora local.
 *
 * toISOString() passa a UTC: a Espanya, entre mitjanit i les dues de la
 * matinada, proposava el dia d'abans.
 */
export function dateInputValue(date = new Date()) {
    const month = String(date.getMonth() + 1).padStart(2, '0');
    const day = String(date.getDate()).padStart(2, '0');
    return `${date.getFullYear()}-${month}-${day}`;
}
