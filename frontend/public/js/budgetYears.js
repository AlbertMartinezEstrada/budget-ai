/**
 * Els anys que es poden obrir a Pressupostos, del més nou al més antic.
 *
 * Inclou el que ve: al desembre es prepara el gener, i Anàlisi › Decisions ja
 * hi desa imports. Acabant en l'any actual, el que s'hi aplicava no es podia
 * ni veure ni corregir fins que canviava l'any.
 */
const YEARS_BACK = 5;

export function budgetYears(today = new Date()) {
    const nextYear = today.getFullYear() + 1;
    return Array.from({ length: YEARS_BACK + 2 }, (unused, offset) => nextYear - offset);
}
