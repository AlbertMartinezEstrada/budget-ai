// Prova de navegador: el que fins ara es comprovava a mà a cada PR.
//
// Entra, importa l'extracte d'exemple per la pantalla fins a desar-lo (amb el
// sopar compartit agrupat amb els seus Bizums a la revisió), i
// recorre totes les vistes i els seus formularis en tema clar i fosc, i després
// en cada idioma. Al final tanca les sessions i comprova que un token copiat
// ja no entra. Falla si hi ha errors de JavaScript, peticions que fallen,
// violacions de la política de seguretat, una capçalera que no diu la vista,
// textos amb poc contrast, una traducció que falta o un text que no hi cap.
//
// Necessita el backend (8000) i el frontend (3000) en marxa, contra una base
// de dades DE PROVA: importa moviments de debò. Per això no arrenca sense
// E2E_BASE_DE_DADES_DE_PROVA=si.
//   E2E_BASE_DE_DADES_DE_PROVA=si E2E_USERNAME=... E2E_PASSWORD=... npm run test:navegador
// CHROMIUM_PATH permet fer servir un Chromium ja instal·lat en lloc del de
// Playwright. Les captures queden a e2e/resultats/.
import { chromium } from 'playwright';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { LANGUAGES, parseProperties } from '../public/js/i18n.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const FRONTEND_URL = process.env.E2E_FRONTEND_URL || 'http://localhost:3000';
const USERNAME = process.env.E2E_USERNAME;
const PASSWORD = process.env.E2E_PASSWORD;
const RESULTS_DIR = path.join(HERE, 'resultats');
const SAMPLE_STATEMENT = path.join(HERE, '..', '..', 'test_bank_statement.csv');
// El sopar de l'extracte (REST. EL TRULL, 32 €), que es comparteix amb els seus dos Bizums.
const DINNER_AMOUNT = /\b32[,.]00\b/;
const DINNER_DEBT = 'Sopar a Girona';
/** Els tres que em deuen el sopar, 8 € cadascú; noms inventats. */
const DINNER_DEBTORS = ['Marta', 'Joan', 'Pau'];
// Un deute a quotes inventat, i la compra de l'extracte (AMAZON, 120,50 €) que en paga la primera.
const INSTALMENT_DEBT = 'Consola a terminis';
const INSTALMENT_AMOUNT = /\b120[,.]50\b/;
// Com backendUrl() d'api.js: sense port és la configuració de producció, amb l'API a /api.
const BACKEND_URL = /:\d+$/.test(FRONTEND_URL) ? FRONTEND_URL.replace(/:\d+$/, ':8000') : `${FRONTEND_URL}/api`;

/** Els missatges del backend de cada idioma: han d'arribar en el de la pantalla. */
const BACKEND_MESSAGES = Object.fromEntries(LANGUAGES.map(({ code }) => [code, parseProperties(fs.readFileSync(
    path.join(HERE, '..', '..', 'backend-java', 'src', 'main', 'resources', 'i18n', `messages_${code}.properties`), 'utf8'))]));

/** Cada vista, i el botó que obre el seu formulari si en té. */
const VIEWS = [
    { view: 'dashboard' },
    { view: 'transactions', formButton: '#add-transaction-btn' },
    { view: 'upload' },
    { view: 'accounts', formButton: '#add-account-btn' },
    { view: 'budgets', formButton: '#add-budget-btn' },
    { view: 'categories', formButton: '#add-category-btn' },
    { view: 'goals', formButton: '#add-goal-btn' },
    { view: 'debts', formButton: '#add-debt-btn' },
    { view: 'transfers', formButton: '#add-transfer-btn' },
    { view: 'recurring', formButton: '#add-recurring-btn' },
    { view: 'analytics' },
    { view: 'analytics/presupuesto' },
    { view: 'analytics/decisiones' },
    { view: 'assistant' },
    { view: 'settings' }
];

if (process.env.E2E_BASE_DE_DADES_DE_PROVA !== 'si') {
    console.error('Aquesta prova importa moviments: feu-la només contra una base de dades de prova, '
        + 'amb E2E_BASE_DE_DADES_DE_PROVA=si. Mai contra la de les vostres finances.');
    process.exit(2);
}
if (!USERNAME || !PASSWORD) {
    console.error('Falten E2E_USERNAME i E2E_PASSWORD (les credencials del backend en marxa).');
    process.exit(2);
}

const failures = [];
let loggedIn = false;
// Mentre es prova la sessió caducada, un 401 és el que toca.
let sessionExpiring = false;
let currentStep = 'entrar';
const fail = (message) => failures.push(`[${currentStep}] ${message}`);

fs.mkdirSync(RESULTS_DIR, { recursive: true });
const browser = await chromium.launch(process.env.CHROMIUM_PATH ? { executablePath: process.env.CHROMIUM_PATH } : {});
// Per provar la configuració de producció en local: el certificat de Caddy per a localhost no és de confiança.
const CONTEXT_OPTIONS = { ignoreHTTPSErrors: process.env.E2E_CERTIFICAT_LOCAL === 'si' };
const page = await browser.newPage({ ...CONTEXT_OPTIONS, viewport: { width: 1300, height: 1000 } });

// Les confirmacions (desar la importació) s'accepten.
page.on('dialog', dialog => dialog.accept());
page.on('pageerror', error => fail(`error de JavaScript: ${error.message}`));
page.on('console', message => {
    // Les peticions fallides ja les compta el listener de 'response', amb l'adreça.
    if (message.type() === 'error' && !message.text().startsWith('Failed to load resource')) {
        fail(`consola: ${message.text().slice(0, 200)}`);
    }
});
page.on('response', response => {
    if (response.status() < 400) return;
    // Abans d'entrar, /auth/me respon 401: és com l'app sap que cal el login.
    if (!loggedIn && response.status() === 401 && response.url().endsWith('/auth/me')) return;
    if (sessionExpiring && response.status() === 401) return;
    fail(`HTTP ${response.status()} ${response.request().method()} ${response.url()}`);
});
page.on('requestfailed', request => {
    // En canviar de vista es tallen les peticions de l'anterior: això no és un error.
    if (request.failure()?.errorText === 'net::ERR_ABORTED') return;
    fail(`petició fallida ${request.url()}: ${request.failure()?.errorText}`);
});
// Les peticions en curs. Sortir d'una vista amb peticions a mig fer les talla,
// i l'aplicació (amb raó) ho registra com a error: abans de sortir, s'espera.
let pendingRequests = 0;
page.on('request', () => pendingRequests++);
page.on('requestfinished', () => pendingRequests--);
page.on('requestfailed', () => pendingRequests--);

/** Fins que no queda cap petició en curs durant mig segon (com a molt, 15 s). */
async function waitForQuietNetwork() {
    const deadline = Date.now() + 15000;
    let quietSince = Date.now();
    while (Date.now() - quietSince < 500 && Date.now() < deadline) {
        if (pendingRequests > 0) quietSince = Date.now();
        await page.waitForTimeout(50);
    }
}

// La política de seguretat no deixa rastre a la consola si no s'escolta.
await page.addInitScript(() => document.addEventListener('securitypolicyviolation', event =>
    console.error(`violació de la política de seguretat: ${event.violatedDirective} (${event.blockedURI})`)));

async function waitForRenderedView() {
    await page.waitForFunction(() => (document.getElementById('main-content')?.children.length || 0) > 0,
        null, { timeout: 15000 });
}

/** Sense transicions: un color a mig canviar no és un problema de contrast. */
async function freezeTransitions() {
    await page.addStyleTag({ content: '*, *::before, *::after { transition: none !important; animation: none !important; }' });
}

async function setTheme(theme) {
    await page.evaluate(dark => document.documentElement.classList.toggle('dark', dark), theme === 'dark');
}

/**
 * Cada text i cada camp visible contra el fons que té a sota (WCAG AA: 4.5:1,
 * 3:1 per al text gran). S'executa dins la pàgina.
 */
function lowContrastTexts() {
    // Un color amb opacitat de Tailwind 4 (bg-red-500/20) surt com a color-mix
    // i el navegador el dona en oklab(): abans es llegia com a transparent i
    // no es mesurava. El que no és rgb() es pinta en un píxel i es llegeix.
    const pixel = document.createElement('canvas').getContext('2d', { willReadFrequently: true });
    const parse = (value) => {
        const match = value.match(/^rgba?\(([^)]+)\)$/);
        if (match) {
            const parts = match[1].split(/[ ,/]+/).filter(Boolean).map(Number);
            return [parts[0], parts[1], parts[2], parts.length > 3 ? parts[3] : 1];
        }
        pixel.clearRect(0, 0, 1, 1);
        pixel.fillStyle = value;
        pixel.fillRect(0, 0, 1, 1);
        const [red, green, blue, alpha] = pixel.getImageData(0, 0, 1, 1).data;
        return [red, green, blue, alpha / 255];
    };
    const over = (top, bottom) => [0, 1, 2].map(channel => top[channel] * top[3] + bottom[channel] * (1 - top[3])).concat(1);
    const backgroundOf = (element) => {
        const layers = [];
        for (let node = element; node; node = node.parentElement) {
            const color = parse(getComputedStyle(node).backgroundColor);
            if (color[3] > 0) layers.push(color);
            if (color[3] >= 1) break;
        }
        return layers.reverse().reduce((result, layer) => over(layer, result), [255, 255, 255, 1]);
    };
    const luminance = (color) => {
        const linear = (value) => {
            const normalized = value / 255;
            return normalized <= 0.03928 ? normalized / 12.92 : ((normalized + 0.055) / 1.055) ** 2.4;
        };
        return 0.2126 * linear(color[0]) + 0.7152 * linear(color[1]) + 0.0722 * linear(color[2]);
    };
    const contrast = (first, second) => {
        const [lighter, darker] = [luminance(first), luminance(second)].sort((left, right) => right - left);
        return (lighter + 0.05) / (darker + 0.05);
    };
    const isVisible = (element) => {
        const box = element.getBoundingClientRect();
        if (box.width === 0 || box.height === 0) return false;
        for (let node = element; node; node = node.parentElement) {
            const style = getComputedStyle(node);
            if (style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) === 0) return false;
        }
        return true;
    };
    const problems = [];
    for (const element of document.querySelectorAll('body *')) {
        if (['SCRIPT', 'STYLE', 'OPTION', 'CANVAS'].includes(element.tagName)) continue;
        const isField = element.matches('input:not([type=checkbox]):not([type=radio]):not([type=hidden]):not([type=file]), select, textarea');
        const hasOwnText = [...element.childNodes].some(node => node.nodeType === 3 && node.textContent.trim());
        if (!isField && !hasOwnText) continue;
        // Les icones són una font; un control desactivat no està obligat a tenir contrast (WCAG).
        if (element.closest('.material-symbols-outlined') || element.disabled || element.closest('[disabled]')) continue;
        if (!isVisible(element)) continue;
        const style = getComputedStyle(element);
        const background = backgroundOf(element);
        const ratio = contrast(over(parse(style.color), background), background);
        const fontSize = parseFloat(style.fontSize);
        const isLarge = fontSize >= 24 || (fontSize >= 18.66 && Number.parseInt(style.fontWeight, 10) >= 700);
        if (ratio < (isLarge ? 3 : 4.5)) {
            const text = isField ? (element.value || element.placeholder || element.tagName)
                : [...element.childNodes].filter(node => node.nodeType === 3).map(node => node.textContent).join(' ');
            problems.push(`«${text.trim().replace(/\s+/g, ' ').slice(0, 40)}» ${ratio.toFixed(2)}:1 (${String(element.className).slice(0, 60)})`);
        }
    }
    return problems;
}

/**
 * Obre la vista des de zero (sense res de l'anterior) i espera que s'hagi
 * pintat. Passa per una pàgina en blanc: anar a una altra #vista només
 * canviaria l'àncora, i recarregar a sobre tallaria les peticions que la vista
 * acaba de començar.
 */
async function openView(view, theme) {
    await page.goto('about:blank');
    await page.goto(`${FRONTEND_URL}/#${view}`);
    // .sidebar ja és a l'HTML abans de comprovar la sessió: el senyal és que
    // la vista hagi pintat alguna cosa.
    await waitForRenderedView();
    await waitForQuietNetwork();
    await freezeTransitions();
    // L'aplicació posa el tema desat en carregar; aquí mana el que es prova.
    await setTheme(theme);
}

async function checkView({ view, formButton }, theme) {
    currentStep = `${view} · ${theme}`;
    await openView(view, theme);

    const content = await page.evaluate(() => document.getElementById('main-content')?.innerText.trim().length || 0);
    if (content === 0) fail('la vista no ha pintat res');

    const [mainView] = view.split('/');
    const titles = await page.evaluate(viewName => ({
        header: document.getElementById('page-title').textContent.trim(),
        tab: document.title,
        menu: [...document.querySelectorAll('.nav-link[data-view]')]
            .find(link => link.dataset.view === viewName)?.querySelector('span:last-child')?.textContent.trim()
    }), mainView);
    if (!titles.menu || titles.header !== titles.menu) fail(`la capçalera diu «${titles.header}» i el menú «${titles.menu}»`);
    if (!titles.tab.startsWith(titles.header)) fail(`la pestanya diu «${titles.tab}»`);

    for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast: ${problem}`);
    await page.screenshot({ path: path.join(RESULTS_DIR, `${view.replace('/', '-')}-${theme}.png`), fullPage: true });

    if (formButton) {
        currentStep = `${view} · ${theme} · formulari`;
        const button = await page.$(formButton);
        if (!button) {
            fail(`no hi ha el botó ${formButton}`);
            return;
        }
        await button.click();
        await page.waitForTimeout(500);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast: ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `${view}-${theme}-formulari.png`) });
    }
}

// ---- Entrar ----

/** Entra per la pantalla d'entrada i torna què ha respost el login. */
async function logIn(targetPage) {
    await targetPage.goto(FRONTEND_URL);
    await targetPage.fill('input[type="text"], input[name="username"]', USERNAME);
    await targetPage.fill('input[type="password"]', PASSWORD);
    // Fins que el login no respon, la cookie de sessió no existeix: si se surt
    // abans de la pàgina, la vista següent torna a demanar el login.
    const [response] = await Promise.all([
        targetPage.waitForResponse(candidate => candidate.url().endsWith('/auth/login')),
        targetPage.keyboard.press('Enter')
    ]);
    return response.status();
}

/** Si la pàgina, oberta de nou, demana entrar: la seva sessió ja no serveix. */
async function asksToLogIn(targetPage) {
    await targetPage.goto(FRONTEND_URL);
    return targetPage.waitForSelector('#login-password', { state: 'visible', timeout: 15000 })
        .then(() => true, () => false);
}

const loginStatus = await logIn(page);
if (loginStatus !== 200) {
    console.error(`El login ha respost ${loginStatus}: reviseu E2E_USERNAME i E2E_PASSWORD.`);
    process.exit(1);
}
loggedIn = true;
await waitForRenderedView();
await waitForQuietNetwork();

// ---- Importar l'extracte d'exemple per la pantalla ----

/**
 * Puja l'extracte i espera la revisió o l'avís que ja hi era. Torna quin dels
 * dos. L'avís el diu el backend, i ha de ser en l'idioma de la pantalla: és la
 * prova que la capçalera Accept-Language hi arriba.
 */
async function uploadSampleStatement(statement = SAMPLE_STATEMENT) {
    await openView('upload', 'light');
    // El camp de fitxer està amagat sota la zona d'arrossegar: n'hi ha prou que hi
    // sigui. La vista el connecta quan ha carregat els comptes (openView ho espera).
    await page.setInputFiles('#file-input', statement);
    await page.waitForSelector('#upload-btn:not([disabled])');
    const [response] = await Promise.all([
        page.waitForResponse(candidate => candidate.url().endsWith('/upload-csv'), { timeout: 30000 }),
        page.click('#upload-btn')
    ]);
    const result = await response.json().catch(() => ({}));
    if (!response.ok() || !['review', 'info'].includes(result.status)) {
        fail(`pujar l'extracte: ${response.status()} «${result.message || result.error || ''}»`);
        return 'error';
    }
    if (result.status === 'review') {
        await page.waitForSelector('#review-section:not(.hidden)');
        return 'revisió';
    }
    const language = await page.evaluate(() => document.documentElement.lang);
    const expected = BACKEND_MESSAGES[language]?.get('upload.all-exist');
    if (result.message !== expected) fail(`l'avís del backend no és en l'idioma de la pantalla (${language}): «${result.message}»`);
    await page.waitForFunction(message => document.getElementById('upload-status').textContent.includes(message),
        result.message, { timeout: 10000 });
    return 'ja hi era';
}

/**
 * L'índex de la fila de la revisió amb aquest import. Sense la IA, l'empresa
 * de totes és «Desconegut»: el sopar és l'únic moviment de 32 €.
 */
async function reviewRowOf(amount) {
    return page.$$eval('#review-body tr[data-index]', (rows, pattern) => rows
        .find(row => new RegExp(pattern).test(row.textContent))?.dataset.index, amount.source);
}

/**
 * El sopar de l'extracte, 32 € entre quatre: em deuen 8 € la Marta, el Joan i
 * el Pau, i els dos Bizums de 8 € que ja han arribat són de la Marta i del
 * Joan. S'agrupa a la revisió, abans d'importar. El formulari es mira en clar
 * i en fosc.
 */
async function shareDinnerWhileReviewing() {
    const dinner = await reviewRowOf(DINNER_AMOUNT);
    if (dinner === undefined) {
        fail('a la revisió no hi ha el sopar de l\'extracte');
        return;
    }
    await page.click(`button[data-action="share-row"][data-index="${dinner}"]`);
    await page.waitForSelector('#shared-modal:not(.hidden)');
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `upload-${theme}-despesa-compartida.png`) });
    }
    await setTheme('light');

    await page.fill('#shared-name', DINNER_DEBT);
    for (const [index, name] of DINNER_DEBTORS.entries()) {
        if (index > 0) await page.click('#shared-add-person');
        await page.fill(`#shared-debtors [data-debtor="${index}"] input[data-field="nom"]`, name);
        await page.fill(`#shared-debtors [data-debtor="${index}"] input[data-field="import"]`, '8');
    }
    const mineText = await page.textContent('#shared-mine');
    if (mineText.replace(/\D/g, '') !== '800') fail(`32 € i em deuen 24 €: la meva part surt «${mineText}»`);
    const candidates = await page.$$('#shared-candidates input[data-candidate]');
    if (candidates.length !== 2) fail(`el sopar té ${candidates.length} Bizums per triar i a l'extracte n'hi ha 2`);
    // Triar-ne un torna a pintar la llista: es busquen cada vegada.
    for (const index of candidates.keys()) {
        await page.locator('#shared-candidates input[data-candidate]').nth(index).check();
    }
    // Un Bizum de la Marta i l'altre del Joan.
    const selects = page.locator('#shared-candidates select[data-candidate-debtor]');
    if (await selects.count() !== 2) fail(`els Bizums triats tenen ${await selects.count()} desplegables de persona en lloc de 2`);
    for (const index of [0, 1]) await selects.nth(index).selectOption(String(index));
    if (await page.isDisabled('#shared-save')) fail(`el repartiment no es pot desar: «${await page.textContent('#shared-error')}»`);
    await page.click('#shared-save');
    await page.waitForSelector('#shared-modal.hidden', { state: 'attached' });

    const linked = await page.$$eval('#review-body input[name="exclos"][disabled]:checked', boxes => boxes.length);
    if (linked !== 2) fail(`a la revisió, ${linked} Bizums surten vinculats al sopar en lloc de 2`);
}

/** Els deutes, tal com els torna el backend. */
async function currentDebts() {
    return page.evaluate(async url => (await fetch(`${url}/debts`, { credentials: 'include' })).json(), BACKEND_URL);
}

/**
 * Un deute a quotes perquè la revisió hi pugui vincular una fila: 361,50 € a
 * 120,50 € al mes des del febrer de l'extracte. Només si encara no hi és.
 */
async function createInstalmentDebt() {
    if ((await currentDebts()).some(debt => debt.nom === INSTALMENT_DEBT)) return;
    const status = await page.evaluate(async ([url, debt]) => {
        const response = await fetch(`${url}/debts`, {
            method: 'POST', credentials: 'include',
            headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(debt)
        });
        // Sense llegir el cos, Playwright no dona la petició per acabada i
        // waitForQuietNetwork esperava els 15 s sencers a cada vista.
        await response.text();
        return response.status;
    }, [BACKEND_URL, {
        nom: INSTALMENT_DEBT, direccio: 'DEC', import: 361.50, data: '2026-01-20', forma_retorn: 'QUOTES',
        quota: 120.50, frequencia: 'MENSUAL', data_primer_pagament: '2026-02-05'
    }]);
    if (status >= 300) fail(`crear el deute a quotes ha respost ${status}`);
}

/**
 * A la revisió, la compra de 120,50 € va al deute a quotes, amb el rebut que
 * toca: abans només es podia vincular editant el moviment després.
 */
async function linkDebtWhileReviewing() {
    const row = await reviewRowOf(INSTALMENT_AMOUNT);
    if (row === undefined) {
        fail('a la revisió no hi ha la compra de 120,50 € de l\'extracte');
        return;
    }
    await page.click(`button[data-action="link-debt"][data-index="${row}"]`);
    await page.waitForSelector('#debt-link-modal:not(.hidden)');
    const options = await page.$$eval('#debt-link-debt option', found => found.map(option => option.textContent));
    const label = options.find(text => text.includes(INSTALMENT_DEBT));
    if (!label) {
        fail(`el deute «${INSTALMENT_DEBT}» no surt entre els deutes: ${options.join(', ')}`);
        return;
    }
    await page.selectOption('#debt-link-debt', { label });
    if (await page.isHidden('#debt-link-receipt-field')) fail('el deute va a quotes i no deixa triar el rebut');
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `upload-${theme}-deute.png`) });
    }
    await setTheme('light');
    await page.click('#debt-link-save');
    await page.waitForSelector('#debt-link-modal.hidden', { state: 'attached' });

    const linked = await page.$eval(`#review-body tr[data-index="${row}"]`, found => ({
        text: found.textContent,
        category: found.querySelector('select[name="categoria"]')?.value
    }));
    if (!linked.text.includes(INSTALMENT_DEBT)) fail('la fila vinculada no diu a quin deute va');
    if (linked.category !== 'Pagament de deutes') fail(`la quota hauria d'anar a Pagament de deutes i va a «${linked.category}»`);
}

/** Importada, la compra ha pagat el primer rebut del deute. */
async function checkInstalmentPaid() {
    const debt = (await currentDebts()).find(candidate => candidate.nom === INSTALMENT_DEBT);
    if (!debt) fail('no hi ha el deute a quotes');
    else if (Number(debt.retornat) !== 120.5 || debt.calendari?.[0]?.estat !== 'PAGAT') {
        fail(`del deute a quotes s'han tornat ${debt.retornat} i el primer rebut està ${debt.calendari?.[0]?.estat}; havia de ser 120,50 i PAGAT`);
    }
}

/**
 * Importat, el sopar surt dividit i hi ha un deute de 8 € per persona: la
 * Marta i el Joan ja l'han tornat i el Pau no.
 */
async function checkSharedDinner() {
    const parts = await page.$$eval('#transactions-body tr', (rows, pattern) => rows
        .find(row => new RegExp(pattern).test(row.textContent))?.querySelector('.parts-toggle')?.textContent.trim(),
        DINNER_AMOUNT.source);
    if (!parts) fail('a Transaccions, el sopar compartit no surt dividit');
    const debts = (await currentDebts()).filter(debt => debt.nom === DINNER_DEBT);
    const expected = { Marta: 0, Joan: 0, Pau: 8 };
    if (debts.length !== 3) fail(`del sopar compartit hi ha ${debts.length} deutes i n'havien de ser 3, un per persona`);
    for (const [name, pending] of Object.entries(expected)) {
        const debt = debts.find(candidate => candidate.persona?.nom === name);
        if (!debt) fail(`no hi ha el deute del sopar de ${name}`);
        else if (Number(debt.import) !== 8 || Number(debt.pendent) !== pending) {
            fail(`el deute del sopar de ${name} és de ${debt.import} i en falten ${debt.pendent}; havia de ser de 8 i en faltaven ${pending}`);
        }
    }
}

/**
 * A Deutes, cada persona té el seu bloc. El Pau m'ho torna en efectiu: es
 * marca a mà com a pagat, sense cap moviment, i ja no en falta res.
 */
async function settleDinnerByHand() {
    await openView('debts', 'light');
    const blocks = await page.$$eval('#debts-list [data-person-name]', found => found.map(title => title.textContent.trim()));
    for (const name of DINNER_DEBTORS) {
        if (!blocks.includes(name)) fail(`a Deutes no hi ha el bloc de ${name}: ${blocks.join(', ')}`);
    }
    const pau = (await currentDebts()).find(debt => debt.nom === DINNER_DEBT && debt.persona?.nom === 'Pau');
    if (!pau) return;
    // La confirmació l'accepta el page.on('dialog') de dalt.
    await Promise.all([
        page.waitForResponse(response => response.url().includes(`/debts/${pau.id}/saldat-a-ma`)),
        page.click(`#debts-list button[data-action="settle"][data-id="${pau.id}"]`)
    ]);
    await page.waitForSelector(`#debts-list button[data-action="undo-settle"][data-id="${pau.id}"]`);
    const settled = (await currentDebts()).find(debt => debt.id === pau.id);
    if (Number(settled.pendent) !== 0 || !settled.saldat_a_ma || Number(settled.pagat_a_ma) !== 8) {
        fail(`marcat a mà, el deute del Pau té ${settled.pendent} pendent i ${settled.pagat_a_ma} pagat a mà; havia de ser 0 i 8`);
    }
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `debts-${theme}-persones.png`), fullPage: true });
    }
    await setTheme('light');
}

/**
 * Un regal apuntat a mà que després surt a l'extracte: la revisió el porta
 * desmarcat i diu per què. Si s'importa igualment, Transaccions avisa que hi és
 * dues vegades, i esborrar-ne un treu l'avís.
 */
async function checkPossibleRepeats() {
    currentStep = 'repetits · revisió';
    await openView('transactions', 'light');
    await page.click('#add-transaction-btn');
    await page.waitForSelector('#transaction-modal:not(.hidden)');
    await page.fill('#new-amount', '45.67');
    await page.fill('#new-date', '2026-03-01');
    await page.fill('#new-company', 'Regal');
    await page.click('#transaction-form button[type="submit"]');
    await page.waitForSelector('#transaction-modal', { state: 'hidden' });
    await waitForQuietNetwork();

    const statement = {
        name: 'marc.csv', mimeType: 'text/csv',
        buffer: Buffer.from('Fecha;Concepto;Importe\n02/03/2026;COMPRA BOTIGA 118;-45,67 EUR\n03/03/2026;FORN;-3,20 EUR\n')
    };
    // Sense clau no hi ha IA: la resposta es completa amb el que hi posaria
    // quan no n'està segura, per veure com ho ensenya la revisió.
    await page.route(url => url.pathname.endsWith('/upload-csv'), async (route) => {
        const response = await route.fetch();
        const body = await response.json();
        const bakery = body.data?.find(line => Number(line.cost) === 3.2);
        if (bakery) Object.assign(bakery, { categoria: 'Menjar i supermercat', categoria_dubtosa: true });
        await route.fulfill({ response, json: body });
    }, { times: 1 });
    if (await uploadSampleStatement(statement) !== 'revisió') {
        fail('l\'extracte de març no arriba a la revisió');
        return;
    }
    const gift = await reviewRowOf(/45[.,]67/);
    const row = page.locator(`#review-body tr[data-index="${gift}"]`);
    if (await row.locator('input[name="inclos"]').isChecked()) fail('el que ja s\'havia apuntat a mà surt marcat per importar');
    if (!/Regal/.test(await row.textContent())) fail('la revisió no diu a quin moviment s\'assembla');
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `upload-${theme}-repetit.png`) });
    }
    await setTheme('light');
    const bakery = page.locator(`#review-body tr[data-index="${await reviewRowOf(/3[.,]20/)}"]`);
    if (await bakery.locator('.doubtful-category').count() !== 1) fail('la revisió no avisa d\'una categoria que la IA no té clara');
    await bakery.locator('select[name="categoria"]').selectOption({ index: 1 });
    if (await bakery.locator('.doubtful-category').count() !== 0) fail('en triar la categoria, l\'avís del dubte no desapareix');
    await row.locator('input[name="inclos"]').check();
    await page.click('#confirm-review');
    await page.waitForFunction(() => /✅/.test(document.getElementById('upload-status')?.textContent || ''), null, { timeout: 30000 });

    currentStep = 'repetits · avís';
    await openView('transactions', 'light');
    await page.waitForSelector('#possible-repeats:not(.hidden)');
    await page.click('#possible-repeats [data-action="toggle-repeats"]');
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `transactions-${theme}-repetits.png`) });
    }
    await setTheme('light');
    const before = Number(await page.textContent('#transaction-count'));
    // El primer del parell és el més antic: el que s'havia apuntat a mà.
    await page.locator('#possible-repeats [data-action="delete-repeat"]').first().click();
    await page.waitForSelector('#possible-repeats', { state: 'hidden' });
    await waitForQuietNetwork();
    const after = Number(await page.textContent('#transaction-count'));
    if (after !== before - 1) fail(`en esborrar el repetit n'hi ha ${after}; n'hi havia ${before}`);
}

/**
 * El forn de l'extracte de març ja té categoria: a l'extracte següent es recorda i,
 * com que està clar, la revisió no l'ensenya fins que es demana.
 */
async function checkRememberedCategory() {
    currentStep = 'importar · categoria recordada';
    const statement = {
        name: 'abril.csv', mimeType: 'text/csv',
        buffer: Buffer.from('Fecha;Concepto;Importe\n12/04/2026;FORN 0412;-4,10 EUR\n20/04/2026;BOTIGA NOVA;-9,35 EUR\n')
    };
    if (await uploadSampleStatement(statement) !== 'revisió') {
        fail('l\'extracte d\'abril no arriba a la revisió');
        return;
    }
    if (await reviewRowOf(/4[.,]10/) !== undefined) fail('la revisió ensenya d\'entrada un moviment que ja està clar');
    if (await reviewRowOf(/9[.,]35/) === undefined) fail('la revisió amaga un moviment sense categoria');
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `upload-${theme}-dubtos.png`) });
    }
    await setTheme('light');
    await page.uncheck('#review-doubts');
    const bakery = page.locator(`#review-body tr[data-index="${await reviewRowOf(/4[.,]10/)}"]`);
    if (!await bakery.locator('select[name="categoria"]').inputValue()) fail('el forn no recorda la categoria que se li va posar');
    await page.click('#cancel-review');
}

/**
 * El resum de dalt de Pressupost, el febrer de l'extracte: el total gastat són
 * les quatre despeses i la meva part del sopar (8 €, no 32 €), 246,79 €.
 */
async function checkMonthTotals() {
    await openView('budgets', 'light');
    // L'any i tot seguit el mes, sense esperar: són dues càrregues, i encara
    // que la primera respongui més tard s'ha de pintar el mes triat. Es fa
    // tardar la del mes d'abans per provar-ho sempre i no quan toqui.
    const currentMonth = await page.inputValue('#budget-month');
    if (currentMonth !== '2') {
        await page.route(url => url.pathname.endsWith('/budgets/monthly-summary') && url.searchParams.get('month') === currentMonth,
            async route => {
                await new Promise(resolve => setTimeout(resolve, 1500));
                await route.continue();
            });
    }
    await page.selectOption('#budget-year', '2025');
    await page.selectOption('#budget-year', '2026');
    await Promise.all([
        page.waitForResponse(response => response.url().includes('/budgets/monthly-summary') && response.url().includes('month=2')),
        page.selectOption('#budget-month', '2')
    ]);
    await waitForQuietNetwork();
    await page.unrouteAll({ behavior: 'wait' });
    const rows = await page.$$eval('#budget-totals tr[data-total]', found => found.map(row => row.dataset.total));
    if (rows.join(' ') !== 'INCOME FIXED VARIABLE SPENT SAVINGS') fail(`el resum del mes té les files ${rows.join(', ')}`);
    // La tercera columna és el real; els dígits no depenen de l'idioma.
    const spent = await page.$eval('#budget-totals tr[data-total="SPENT"] td:nth-child(3)', cell => cell.textContent.replace(/\D/g, ''))
        .catch(() => '');
    if (spent !== '24679') fail(`al resum del febrer, el total gastat surt «${spent}» i havia de ser 246,79 €`);
}

/**
 * Un doble clic a Desar envia una sola petició. Dues creaven dues
 * transferències i movien els diners dues vegades. La resposta es falseja i
 * triga una mica: així no es desa res i el segon clic sempre arriba a mig desar.
 */
async function checkDoubleClickSavesOnce() {
    const forms = [
        { view: 'transfers', name: 'transfer', path: '/gastos', fields: { amount: '10' }, needsTwoAccounts: true },
        { view: 'accounts', name: 'account', path: '/accounts', fields: { name: 'Prova', balance: '10' } },
        { view: 'goals', name: 'goal', path: '/goals', fields: { name: 'Prova', target: '10' } },
        { view: 'recurring', name: 'recurring', path: '/recurring', fields: { name: 'Prova', amount: '10', 'next-date': '2026-03-05' } },
        { view: 'budgets', name: 'budget', path: '/budgets', fields: { limit: '10' } }
    ];
    for (const { view, name, path: apiPath, fields, needsTwoAccounts } of forms) {
        currentStep = `doble clic · ${view}`;
        if (needsTwoAccounts) {
            // Amb un sol compte de prova no es pot triar res: s'hi posen dos.
            await page.route(url => url.pathname.endsWith('/accounts'), route => route.fulfill({
                json: [{ id: 1, nom: 'Prova', tipus: 'CORRIENTE', saldo_actual: 100 }, { id: 2, nom: 'Prova 2', tipus: 'CORRIENTE', saldo_actual: 0 }],
                headers: { 'Access-Control-Allow-Origin': FRONTEND_URL, 'Access-Control-Allow-Credentials': 'true' }
            }));
        }
        await openView(view, 'light');
        let sent = 0;
        await page.route(url => url.pathname.endsWith(apiPath), async (route) => {
            if (route.request().method() !== 'POST') return route.continue();
            sent++;
            await new Promise(resolve => setTimeout(resolve, 400));
            return route.fulfill({
                json: {},
                headers: { 'Access-Control-Allow-Origin': FRONTEND_URL, 'Access-Control-Allow-Credentials': 'true' }
            });
        });
        await page.click(`#add-${name}-btn`);
        await page.waitForSelector(`#${name}-modal:not(.hidden)`);
        for (const [field, value] of Object.entries(fields)) await page.fill(`#${name}-${field}`, value);
        // La categoria és obligatòria i surt sense triar.
        if (name === 'recurring') await page.selectOption('#recurring-category', { index: 1 });
        if (needsTwoAccounts) await page.selectOption('#transfer-destination', '2');
        await page.dblclick(`#${name}-form button[type="submit"]`);
        await page.waitForSelector(`#${name}-modal`, { state: 'hidden' });
        await waitForQuietNetwork();
        if (sent !== 1) fail(`un doble clic a Desar ha enviat ${sent} peticions`);
        await page.unrouteAll({ behavior: 'wait' });
    }
}

/** En obrir un formulari s'hi pot escriure directament, i Escape el tanca. */
async function checkModalKeyboard() {
    currentStep = 'teclat dels formularis';
    await openView('accounts', 'light');
    await page.click('#add-account-btn');
    await page.waitForFunction(() => document.activeElement?.id === 'account-name', null, { timeout: 5000 })
        .catch(() => fail('en obrir el formulari, el cursor no va al primer camp'));
    await page.keyboard.press('Escape');
    if (await page.isVisible('#account-modal')) fail('Escape no tanca el formulari');
}

/** Si la sessió caduca amb un formulari a mitges, en tornar a entrar continua obert i escrit. */
async function checkExpiredSessionKeepsForm() {
    currentStep = 'sessió caducada amb un formulari obert';
    await openView('accounts', 'light');
    await waitForQuietNetwork();
    await page.click('#add-account-btn');
    await page.fill('#account-name', 'A mig escriure');
    sessionExpiring = true;
    await page.context().clearCookies();
    await page.click('#account-form button[type="submit"]');
    await page.waitForSelector('#login-password', { state: 'visible' });
    await page.fill('#login-username', USERNAME);
    await page.fill('#login-password', PASSWORD);
    await page.click('#login-submit');
    await page.waitForSelector('#login-screen', { state: 'detached' });
    await waitForQuietNetwork();
    sessionExpiring = false;
    if (!await page.isVisible('#account-modal') || await page.inputValue('#account-name') !== 'A mig escriure') {
        fail('en tornar a entrar, el formulari s\'ha perdut');
    }
    await page.keyboard.press('Escape');
}

/** Al desembre es prepara el gener: l'any que ve s'ha de poder obrir. */
async function checkNextYearBudget() {
    currentStep = 'pressupost · any que ve';
    await openView('budgets', 'light');
    const nextYear = String(new Date().getFullYear() + 1);
    await Promise.all([
        page.waitForResponse(response => response.url().includes('/budgets/monthly-summary') && response.url().includes(`year=${nextYear}`)),
        page.selectOption('#budget-year', nextYear)
    ]);
    await waitForQuietNetwork();
}

currentStep = 'importar';
await createInstalmentDebt();
// En una base de dades nova surt la revisió; si la prova ja s'ha fet abans, avisa que hi és.
const firstImport = await uploadSampleStatement() === 'revisió';
if (firstImport) {
    const reviewRows = await page.$$eval('#review-body tr', rows => rows.length);
    if (reviewRows !== 7) fail(`la revisió mostra ${reviewRows} moviments i l'extracte en té 7`);
    currentStep = 'importar · despesa compartida';
    await shareDinnerWhileReviewing();
    currentStep = 'importar · deute';
    await linkDebtWhileReviewing();
    currentStep = 'importar';
    await page.click('#confirm-review');
    await page.waitForFunction(() => /✅/.test(document.getElementById('upload-status')?.textContent || ''), null, { timeout: 30000 })
        .catch(async () => fail(`desar la importació no ha acabat bé: «${await page.textContent('#upload-status')}»`));
}

// Tornar a pujar el mateix extracte no és un error: ha de dir que ja hi és.
currentStep = 'importar · el mateix extracte una altra vegada';
if (await uploadSampleStatement() !== 'ja hi era') fail('el mateix extracte, pujat dues vegades, torna a sortir per revisar');

currentStep = 'importar · comprovació';
await openView('transactions', 'light');
const savedCount = Number(await page.textContent('#transaction-count'));
if (!(savedCount >= 7)) fail(`a Transaccions n'hi ha ${savedCount}; n'haurien de ser almenys els 7 importats`);
if (firstImport) {
    await checkSharedDinner();
    await checkInstalmentPaid();
    currentStep = 'deutes · per persona';
    await settleDinnerByHand();
    currentStep = 'pressupost · resum del mes';
    await checkMonthTotals();
    await checkPossibleRepeats();
    await checkRememberedCategory();
}
await checkDoubleClickSavesOnce();
await checkNextYearBudget();
await checkModalKeyboard();
await checkExpiredSessionKeepsForm();

/** Categories proposades: es pot treure i canviar cada una, i només s'envien les marcades. */
async function checkProposals() {
    const headers = { 'Access-Control-Allow-Origin': FRONTEND_URL, 'Access-Control-Allow-Credentials': 'true' };
    const proposal = (id, company, type, category) => ({
        moviment: { id, data: '2026-09-03', type, cost: 42.5, empresa: company }, categoria: category, motiu: 'Ho dius <i>sempre</i>'
    });
    let confirmed = null;
    await page.route(url => url.pathname.endsWith('/asistente/propostes'), route => route.fulfill({
        json: [proposal(1, 'La <i>Tasca</i>', 'EXPENSE', 'Menjar i supermercat'), proposal(2, 'Botiga', 'INCOME', 'Menjar i supermercat')], headers
    }));
    await page.route(url => url.pathname.endsWith('/asistente/propostes/confirmar'), async (route) => {
        if (route.request().method() === 'OPTIONS') return route.continue();
        confirmed = route.request().postDataJSON();
        return route.fulfill({ json: { aplicades: 1, omeses: 0 }, headers });
    });
    await page.click('#proposals-ask');
    const rows = page.locator('[data-proposal]');
    await rows.first().waitFor({ timeout: 5000 }).catch(() => fail('les propostes no surten'));
    if (await rows.locator('i').count()) fail("una proposta s'interpreta com a HTML");
    for (const row of await rows.all()) {
        // La segona és una devolució: un ingrés amb categoria de despesa.
        if (await row.locator('select').inputValue() !== 'Menjar i supermercat') fail('la categoria proposada no surt triada');
    }
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
    }
    await setTheme('light');
    await page.locator('#assistant-proposals').screenshot({ path: path.join(RESULTS_DIR, 'assistant-propostes.png') });
    await rows.nth(1).locator('input').uncheck();
    const other = await rows.first().locator('select option').first().getAttribute('value');
    await rows.first().locator('select').selectOption(other);
    await page.click('#proposals-form button[type="submit"]');
    await page.waitForFunction(() => document.getElementById('proposals-form').hidden, null, { timeout: 5000 })
        .catch(() => fail('després de desar, les propostes es queden'));
    if (JSON.stringify(confirmed) !== JSON.stringify([{ id: 1, categoria: other }])) {
        fail(`en desar les propostes s'envia: ${JSON.stringify(confirmed)}`);
    }
}

/**
 * L'assistent. Aquí no hi ha clau de Gemini, així que la resposta es posa a mà:
 * el que es mira és la pantalla. La pregunta ha d'arribar en l'idioma triat, i
 * el text de la resposta no s'ha d'interpretar com a HTML.
 */
async function checkAssistant() {
    currentStep = 'assistent';
    await openView('assistant', 'light');
    const asked = [];
    await page.route(url => url.pathname.endsWith('/asistente'), async (route) => {
        asked.push(route.request().postDataJSON().pregunta);
        await route.fulfill({
            json: { resposta: 'Has gastat 84,30 € en <b>Restaurants</b>.' },
            headers: { 'Access-Control-Allow-Origin': FRONTEND_URL, 'Access-Control-Allow-Credentials': 'true' }
        });
    });
    await page.fill('#assistant-question', 'Quant he gastat en restaurants?');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => /84,30/.test(document.getElementById('assistant-log').textContent), null, { timeout: 5000 })
        .catch(() => fail('la resposta de l\'assistent no surt'));
    if (await page.locator('#assistant-log b').count()) fail('la resposta de l\'assistent s\'interpreta com a HTML');
    if (await page.inputValue('#assistant-question')) fail('després de la resposta, la pregunta es queda escrita');

    await checkProposals();

    // Els documents: sense clau no se'n pot desar cap de debò.
    const contract = 'contracte <b>gimnàs</b>.pdf';
    let stored = [];
    const cors = { 'Access-Control-Allow-Origin': FRONTEND_URL, 'Access-Control-Allow-Credentials': 'true' };
    await page.route(url => url.pathname.endsWith('/documents'), async (route) => {
        const method = route.request().method();
        if (method === 'POST') stored = [{ nom: contract, pagines: 3 }];
        if (method === 'DELETE') stored = new URL(route.request().url()).searchParams.get('nom') === contract ? [] : stored;
        if (method === 'DELETE') return route.fulfill({ status: 204, headers: cors });
        return method === 'OPTIONS' ? route.continue() : route.fulfill({ json: method === 'POST' ? stored[0] : stored, headers: cors });
    });
    await page.route(url => url.pathname.endsWith('/documents/pregunta'), route => route.fulfill({
        json: { resposta: "Amb 15 dies d'avís.", fonts: [{ document: contract, pagina: 2 }] }, headers: cors
    }));
    await page.setInputFiles('#documents-file', { name: 'contracte.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4') });
    await page.click('#documents-upload button');
    await page.locator('[data-delete-document]').waitFor({ timeout: 5000 }).catch(() => fail('el document pujat no surt a la llista'));
    await page.fill('#documents-question', 'Com em dono de baixa?');
    await page.keyboard.press('Enter');
    const source = page.locator('#documents-log .answer-note');
    await source.waitFor({ timeout: 5000 }).catch(() => fail('la resposta no diu de quin document surt'));
    if (!(await source.textContent()).includes(contract)) fail('la font no surt tal com es diu el document');
    if (await page.locator('#assistant-documents b').count()) fail("el nom d'un document s'interpreta com a HTML");

    await page.click('[data-example]');
    await page.waitForFunction(() => document.querySelectorAll('#assistant-log .answer').length === 2, null, { timeout: 5000 });
    await waitForQuietNetwork();
    if (asked.length !== 2 || asked[0] !== 'Quant he gastat en restaurants?') fail(`a l'assistent li arriba: ${JSON.stringify(asked)}`);
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `assistant-${theme}-resposta.png`), fullPage: true });
    }
    // La confirmació l'accepta el page.on('dialog') de dalt.
    await page.click('[data-delete-document]');
    await page.waitForFunction(() => !document.querySelector('[data-delete-document]'), null, { timeout: 5000 })
        .catch(() => fail('el document tret continua a la llista'));
    await setTheme('light');
    await page.unrouteAll({ behavior: 'wait' });
}
await checkAssistant();

/** La cerca per significat, amb la resposta posada a mà pel mateix motiu que la de l'assistent. */
async function checkSemanticSearch() {
    currentStep = 'cerca per significat';
    await openView('transactions', 'light');
    const searched = [];
    await page.route(url => url.pathname.endsWith('/gastos/cerca'), async (route) => {
        const text = new URL(route.request().url()).searchParams.get('text');
        searched.push(text);
        await route.fulfill({
            json: text === 'res' ? [] : [{ similitud: 0.8, moviment: {
                id: 1, data: '2026-09-03', type: 'EXPENSE', cost: 42.5, empresa: 'La <i>Tasca</i>', categoria: 'Bars i restaurants'
            } }],
            headers: { 'Access-Control-Allow-Origin': FRONTEND_URL, 'Access-Control-Allow-Credentials': 'true' }
        });
    });
    const results = page.locator('#semantic-search-results');
    await page.fill('#semantic-search-text', 'sopar & amics');
    await page.keyboard.press('Enter');
    await results.locator('li').waitFor({ timeout: 5000 }).catch(() => fail('la cerca no ensenya res'));
    if (!/La <i>Tasca<\/i>/.test(await results.textContent())) fail('el nom de l\'empresa s\'interpreta com a HTML');
    if (searched[0] !== 'sopar & amics') fail(`a la cerca li arriba «${searched[0]}»`);
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `transactions-${theme}-cerca.png`) });
    }
    await setTheme('light');
    await page.fill('#semantic-search-text', 'res');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => document.querySelector('#semantic-search-results p'), null, { timeout: 5000 })
        .catch(() => fail('sense resultats, la cerca no ho diu'));
    await page.fill('#semantic-search-text', '');
    if ((await results.textContent()).trim()) fail('en buidar la cerca, els resultats es queden');
    await page.unrouteAll({ behavior: 'wait' });
}
await checkSemanticSearch();

// ---- Totes les vistes, en clar i en fosc ----
for (const theme of ['light', 'dark']) {
    for (const entry of VIEWS) await checkView(entry, theme);
}

// ---- Al mòbil ----
const DESKTOP = { width: 1300, height: 1000 };
// 667 px d'alt i no 844: el teclat i les barres del navegador en treuen un tros.
const PHONE = { width: 390, height: 667 };

/**
 * El que surt de la pantalla del mòbil i no s'hi pot arribar: el contingut més
 * ample que la finestra o un formulari que en sobresurt. Una taula dins d'un
 * bloc que es desplaça de costat sí que val.
 */
function offScreenOnPhone() {
    const scrollsSideways = (element) => {
        for (let node = element.parentElement; node && node.id !== 'main-content'; node = node.parentElement) {
            if (['auto', 'scroll'].includes(getComputedStyle(node).overflowX)) return true;
        }
        return false;
    };
    const describe = (element) => `${element.tagName.toLowerCase()}${element.id ? `#${element.id}` : ''}`
        + ` «${(element.innerText || element.value || '').trim().replace(/\s+/g, ' ').slice(0, 30)}»`;
    const outside = [...document.querySelectorAll('.top-bar *, .bottom-nav *, #main-content *')].filter(element => {
        const box = element.getBoundingClientRect();
        if (box.width === 0 || box.height === 0) return false;
        const style = getComputedStyle(element);
        if (style.visibility === 'hidden' || element.closest('.material-symbols-outlined, svg, option')) return false;
        return (box.right > window.innerWidth + 1 || box.left < -1) && !scrollsSideways(element);
    });
    // Només el de fora de tot: si un bloc sobresurt, tots els seus fills també.
    return outside.filter(element => !outside.includes(element.parentElement)).slice(0, 5)
        .map(element => `no hi cap: ${describe(element)}, fins a ${Math.round(element.getBoundingClientRect().right)} px`);
}

/** El formulari obert s'ha de poder veure sencer, encara que calgui desplaçar-lo. */
function unreachableFormParts() {
    const overlay = [...document.querySelectorAll('[id$="-modal"]')].find(modal => modal.offsetParent !== null
        || getComputedStyle(modal).display !== 'none');
    if (!overlay) return [];
    const problems = [];
    const panel = overlay.firstElementChild;
    const box = panel.getBoundingClientRect();
    const scrolls = [overlay, panel].some(element => ['auto', 'scroll'].includes(getComputedStyle(element).overflowY));
    if ((box.top < 0 || box.bottom > window.innerHeight + 1) && !(scrolls && box.top >= 0)) {
        problems.push(`el formulari #${overlay.id} va de ${Math.round(box.top)} a ${Math.round(box.bottom)} px i no s'hi arriba`);
    }
    return problems;
}

/**
 * El botó del tema: canvia a l'instant, es desa als ajustos i es recorda. En
 * tornar a carregar, la pàgina ja ha de sortir en fosc abans que contesti el
 * backend, i a Anàlisi els gràfics s'han de tornar a pintar sense perdre el
 * període triat.
 */
async function checkThemeToggle() {
    currentStep = 'tema · botó';
    const isDark = () => page.evaluate(() => document.documentElement.classList.contains('dark'));
    const toggle = async () => {
        await Promise.all([
            page.waitForResponse(response => response.url().endsWith('/settings') && response.request().method() !== 'GET'
                && response.request().method() !== 'OPTIONS'),
            page.click('#theme-toggle')
        ]);
        await waitForQuietNetwork();
    };
    await openView('analytics', 'light');
    await page.selectOption('#general-kind', { index: 1 });
    await waitForQuietNetwork();
    const kind = await page.inputValue('#general-kind');
    const axisColor = () => page.evaluate(() => window.Chart.getChart('evolution-chart')?.options.scales.y.ticks.color);
    const lightAxis = await axisColor();
    await toggle();
    if (!await isDark()) fail('el botó no posa el tema fosc');
    if (!lightAxis || await axisColor() === lightAxis) fail('en canviar de tema, el gràfic es queda amb els colors del clar');
    if (await page.inputValue('#general-kind') !== kind) fail('en canviar de tema es perd el període triat');

    await page.route(url => url.pathname.endsWith('/auth/me'), async route => {
        await new Promise(resolve => setTimeout(resolve, 1000));
        await route.continue();
    }, { times: 1 });
    await page.goto('about:blank');
    await page.goto(`${FRONTEND_URL}/#settings`, { waitUntil: 'domcontentloaded' });
    if (!await isDark()) fail('en tornar a carregar, la pàgina surt en clar fins que contesta el backend');
    await page.waitForSelector('#settings-content', { state: 'visible' });
    await waitForQuietNetwork();
    if (await page.inputValue('input[name="theme"]:checked') !== 'dark') fail('Configuració no diu que el tema és el fosc');
    await toggle();
    if (await isDark()) fail('el botó no torna al tema clar');
    if (await page.inputValue('input[name="theme"]:checked') !== 'light') fail('el botó no canvia el tema marcat a Configuració');
}
await checkThemeToggle();

/** El menú: plegat d'entrada, s'obre amb el botó i es tanca triant una vista o amb Escape. */
async function checkMobileMenu() {
    currentStep = 'mòbil · menú';
    await openView('dashboard', 'light');
    if (await page.isVisible('#sidebar')) fail('el menú surt obert en entrar');
    await page.click('#menu-open');
    await page.waitForSelector('#sidebar', { state: 'visible' });
    for (const theme of ['light', 'dark']) {
        await setTheme(theme);
        for (const problem of await page.evaluate(lowContrastTexts)) fail(`poc contrast (${theme}): ${problem}`);
        await page.screenshot({ path: path.join(RESULTS_DIR, `mobil-menu-${theme}.png`) });
    }
    await page.keyboard.press('Escape');
    await page.waitForSelector('#sidebar', { state: 'hidden' });
    if (!await page.evaluate(() => document.activeElement?.id === 'menu-open')) fail('en tancar el menú, el focus no torna al botó');

    await page.click('#menu-open');
    await page.click('#sidebar [data-view="debts"]');
    await page.waitForSelector('#sidebar', { state: 'hidden' });
    await page.waitForSelector('#add-debt-btn');
    if (await page.evaluate(() => document.getElementById('main').inert)) fail('amb el menú tancat, la pàgina no respon');
    await waitForQuietNetwork();
    const marked = () => page.$$eval('.bottom-nav .active', links => links.map(link => link.id || link.dataset.view).join(' '));
    if (await marked() !== 'menu-open') fail(`a Deutes, la barra de baix marca «${await marked()}» i no «Més»`);
    await page.click('.bottom-nav [data-view="transactions"]');
    await page.waitForSelector('#add-transaction-btn');
    await waitForQuietNetwork();
    if (await marked() !== 'transactions') fail(`a Moviments, la barra de baix marca «${await marked()}»`);
}

await page.setViewportSize(PHONE);
await checkMobileMenu();
for (const { view, formButton } of VIEWS) {
    currentStep = `${view} · mòbil`;
    await openView(view, 'light');
    for (const problem of await page.evaluate(offScreenOnPhone)) fail(problem);
    await page.screenshot({ path: path.join(RESULTS_DIR, `${view.replace('/', '-')}-mobil.png`) });
    if (!formButton) continue;
    currentStep = `${view} · mòbil · formulari`;
    await page.click(formButton);
    await page.waitForTimeout(300);
    for (const problem of await page.evaluate(offScreenOnPhone)) fail(problem);
    for (const problem of await page.evaluate(unreachableFormParts)) fail(problem);
    await page.screenshot({ path: path.join(RESULTS_DIR, `${view}-mobil-formulari.png`) });
}
await page.setViewportSize(DESKTOP);

// ---- Cada idioma ----

/** Tria l'idioma a Configuració, com ho faria qualsevol, i espera la vista ja traduïda. */
async function chooseLanguage(code) {
    await openView('settings', 'light');
    await page.waitForSelector('#settings-content', { state: 'visible' });
    await page.selectOption('#setting-language', code);
    await page.waitForFunction(language => document.documentElement.lang === language
        && document.getElementById('settings-content')?.offsetParent !== null, code, { timeout: 15000 });
    await waitForQuietNetwork();
}

/**
 * Un text que no hi cap: la pàgina s'eixampla més que la finestra, o un enllaç
 * del menú talla el seu nom. El portuguès i l'anglès tenen textos més llargs
 * que el català.
 */
function overflowingTexts() {
    const problems = [];
    const root = document.documentElement;
    if (root.scrollWidth > root.clientWidth + 1) problems.push(`la pàgina fa ${root.scrollWidth}px i la finestra ${root.clientWidth}px`);
    for (const link of document.querySelectorAll('.sidebar .nav-link')) {
        if (link.scrollWidth > link.clientWidth + 1) problems.push(`el menú talla «${link.textContent.trim()}»`);
    }
    return problems;
}

/** Els noms de la barra de baix del mòbil, que té cinc botons en 390 px, sense tallar ni partir. */
function overflowingBottomNav() {
    return [...document.querySelectorAll('.bottom-link span:last-child')]
        .filter(label => label.getBoundingClientRect().width > label.parentElement.clientWidth || label.offsetHeight > 24)
        .map(label => `la barra de baix no té lloc per a «${label.textContent}»`);
}

for (const { code } of [...LANGUAGES].reverse()) {
    const messages = parseProperties(fs.readFileSync(path.join(HERE, '..', 'public', 'lang', `Language_${code}.properties`), 'utf8'));
    currentStep = `idioma ${code}`;
    await chooseLanguage(code);
    const menu = await page.$$eval('.sidebar .nav-link[data-view]', links => links.map(link =>
        [link.dataset.view, link.querySelector('span:last-child').textContent.trim()]));
    for (const [view, label] of menu) {
        if (label !== messages.get(`nav.${view}`)) fail(`el menú diu «${label}» a ${view} i en ${code} és «${messages.get(`nav.${view}`)}»`);
    }
    await page.setViewportSize(PHONE);
    for (const problem of await page.evaluate(overflowingBottomNav)) fail(problem);
    await page.setViewportSize(DESKTOP);
    for (const { view } of VIEWS) {
        currentStep = `${view} · ${code}`;
        await openView(view, 'light');
        if (await page.evaluate(() => document.documentElement.lang) !== code) fail('la pàgina no és en aquest idioma');
        for (const problem of await page.evaluate(overflowingTexts)) fail(problem);
        await page.screenshot({ path: path.join(RESULTS_DIR, `${view.replace('/', '-')}-${code}.png`), fullPage: true });
    }
}

// ---- Sessions: sortir i «tancar les altres» les tanquen de debò ----
currentStep = 'sessions · tancar les altres';
const otherBrowser = await browser.newContext(CONTEXT_OPTIONS);
const otherPage = await otherBrowser.newPage();
if (await logIn(otherPage) !== 200) fail('el segon navegador no ha pogut entrar');
await openView('settings', 'light');
await page.waitForSelector('#sessions-list [data-session]');
const listedSessions = await page.$$eval('#sessions-list [data-session]', rows => rows.map(row => row.dataset.session));
if (listedSessions.length < 2) fail(`Configuració ensenya ${listedSessions.length} sessions i n'hi ha almenys dues d'obertes`);
if (listedSessions.filter(kind => kind === 'actual').length !== 1) fail('Configuració no marca una sola sessió com a «aquesta»');
await page.click('#close-other-sessions-btn');
await page.waitForFunction(() => document.querySelectorAll('#sessions-list [data-session]').length === 1
    && document.getElementById('close-other-sessions-btn').disabled, null, { timeout: 15000 })
    .catch(() => fail('després de tancar les altres, Configuració no en deixa només una'));
if (!await asksToLogIn(otherPage)) fail('el segon navegador continua dins després de tancar-ne la sessió');
await otherBrowser.close();

// La cookie d'abans de sortir, copiada a un altre navegador: abans servia set dies més.
currentStep = 'sessions · sortir';
const [sessionCookie] = (await page.context().cookies()).filter(cookie => cookie.name === 'budget_session');
loggedIn = false;
await Promise.all([
    page.waitForResponse(response => response.url().endsWith('/auth/logout')),
    page.click('#logout-btn')
]);
await page.waitForSelector('#login-password', { state: 'visible' });
const copiedBrowser = await browser.newContext(CONTEXT_OPTIONS);
await copiedBrowser.addCookies([sessionCookie]);
if (!await asksToLogIn(await copiedBrowser.newPage())) fail('una còpia de la cookie continua entrant després de sortir');
await copiedBrowser.close();

await browser.close();

if (failures.length) {
    console.error(`\n✗ ${failures.length} problemes:`);
    for (const failure of failures) console.error(`  · ${failure}`);
    process.exit(1);
}
console.log(`✓ Importació i ${VIEWS.length} vistes en clar i en fosc i en ${LANGUAGES.length} idiomes, `
    + 'sense errors, textos amb poc contrast ni traduccions que faltin; sortir tanca la sessió de debò.');
