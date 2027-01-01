-- Taula de Categories
-- Formen un arbre: una categoria amb fills és un grup i una sense fills és
-- una fulla. Les transaccions només s'assignen a fulles.
CREATE TABLE IF NOT EXISTS categories (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(100) UNIQUE NOT NULL,
    -- Grup al qual pertany. NULL = categoria de primer nivell.
    -- ON DELETE SET NULL: esborrar un grup no ha d'arrossegar els seus fills
    -- ni, per tant, les transaccions que hi pengen.
    parent_id BIGINT REFERENCES categories(id) ON DELETE SET NULL,
    -- Vol dir dues coses segons on estigui:
    --   a una FULLA, com es mesura: FIXED pel prorrateig, VARIABLE pel gasto
    --     real del mes. NULL compta com a VARIABLE.
    --   a un BLOC de primer nivell, a quina secció del repartiment va: FIXED,
    --     VARIABLE, SAVINGS (estalvi i inversió) o INCOME. NULL la dedueix de
    --     les seves fulles.
    -- INCOME només té sentit a un bloc: marca els diners que entren, que ni es
    -- prorrategen ni es comparen amb un sostre.
    tipus_cost VARCHAR(20) CHECK (tipus_cost IN ('FIXED', 'VARIABLE', 'INCOME', 'SAVINGS'))
);

-- Taula d'Empreses
CREATE TABLE IF NOT EXISTS companies (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(255) UNIQUE NOT NULL
);

-- Taula de Comptes (Cuentas bancarias/efectivo)
CREATE TABLE IF NOT EXISTS accounts (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(100) NOT NULL,
    tipus VARCHAR(50) CHECK (tipus IN ('CORRIENTE', 'AHORRO', 'EFECTIVO', 'TARJETA', 'INVERSIONES')) DEFAULT 'CORRIENTE',
    saldo_actual DECIMAL(15, 2) DEFAULT 0.00,
    moneda VARCHAR(5) DEFAULT 'EUR',
    activa BOOLEAN DEFAULT TRUE,
    color VARCHAR(7), -- Per al frontend (hex color)
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Les persones dels deutes: qui em deu la seva part d'un sopar, a qui dec un
-- préstec. Deutes ensenya junts els d'una mateixa persona.
CREATE TABLE IF NOT EXISTS people (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(150) NOT NULL UNIQUE
);

-- Deutes i préstecs, en els dos sentits: el que dec i el que em deuen.
-- No són ni un ingrés ni una despesa: quan em deixen 1.000 € el saldo puja però
-- no soc més ric. Aquí només es porta qui deu què i com s'ha acordat tornar-ho.
-- El que ja s'ha retornat no es desa: surt dels moviments vinculats
-- (transactions.deute_id), perquè dues xifres acabarien no quadrant.
CREATE TABLE IF NOT EXISTS debts (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(150) NOT NULL,
    -- DEC: me'ls han deixat. EM_DEUEN: els he deixat jo.
    direccio VARCHAR(10) NOT NULL CHECK (direccio IN ('DEC', 'EM_DEUEN')),
    import DECIMAL(15, 2) NOT NULL CHECK (import > 0),
    data DATE NOT NULL,
    -- LLIURE: sense calendari. UNIC: tot de cop a data_primer_pagament.
    -- QUOTES: "quota" cada "frequencia" des de data_primer_pagament.
    forma_retorn VARCHAR(10) NOT NULL DEFAULT 'LLIURE' CHECK (forma_retorn IN ('LLIURE', 'UNIC', 'QUOTES')),
    quota DECIMAL(15, 2) CHECK (quota IS NULL OR quota > 0),
    frequencia VARCHAR(20) CHECK (frequencia IN ('SETMANAL', 'MENSUAL', 'TRIMESTRAL')),
    data_primer_pagament DATE,
    -- Fulla on el pressupost reserva les quotes d'un deute que dec.
    category_id BIGINT REFERENCES categories(id) ON DELETE SET NULL,
    notes TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    -- Amb qui és el deute. Opcional: un préstec del banc no és de ningú.
    persona_id BIGINT REFERENCES people(id) ON DELETE SET NULL,
    -- El dia que es va marcar com a pagat a mà, sense cap moviment (efectiu,
    -- o es dona per tancat). Llavors no queda res pendent.
    saldat_a_ma DATE
);

-- Rebuts trets del calendari d'un deute a quotes. Amb descompte zero, saltat:
-- aquell mes no toca i el pla s'allarga pel final. Amb descompte, el rebut
-- desapareix i el seu import es resta del deute (una rebaixa).
CREATE TABLE IF NOT EXISTS debt_removed_receipts (
    id BIGSERIAL PRIMARY KEY,
    deute_id BIGINT NOT NULL REFERENCES debts(id) ON DELETE CASCADE,
    data DATE NOT NULL,
    descompte DECIMAL(15, 2) NOT NULL DEFAULT 0 CHECK (descompte >= 0),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT debt_removed_receipts_deute_data_key UNIQUE (deute_id, data)
);

-- Taula de Transaccions (Evolució de 'despeses')
CREATE TABLE IF NOT EXISTS transactions (
    id BIGSERIAL PRIMARY KEY,
    data DATE NOT NULL,
    category_id BIGINT REFERENCES categories(id),
    company_id BIGINT REFERENCES companies(id),
    account_id BIGINT REFERENCES accounts(id) ON DELETE SET NULL,
    descripcio_curta TEXT,
    import DECIMAL(15, 2) NOT NULL,
    saldo_resultant DECIMAL(15, 2), -- El 'Saldo' del CSV
    tipus VARCHAR(20) CHECK (tipus IN ('EXPENSE', 'INCOME', 'TRANSFER')),
    concepte_original TEXT,
    compte_nom VARCHAR(100) DEFAULT 'Principal', -- Per si tens diversos comptes
    moneda VARCHAR(5) DEFAULT 'EUR',
    -- Diners que no compten al pressupost. Un traspàs entre comptes del dia a
    -- dia es desa així: els diners només canvien de lloc.
    exclos_pressupost BOOLEAN NOT NULL DEFAULT FALSE,
    -- Deute que mou: una devolució, o l'entrada o sortida del préstec. És
    -- independent de la categoria, que és la que diu com compta al pressupost.
    deute_id BIGINT REFERENCES debts(id) ON DELETE SET NULL,
    -- El rebut del deute que paga, pel seu dia. NULL = el que toca: el primer
    -- que encara no està pagat.
    deute_rebut DATE,
    -- L'altre compte propi d'un traspàs (Principal → Revolut). NULL = no ho és.
    -- Mou el saldo dels dos comptes; la línia de l'altre extracte és el mateix
    -- diner i en importar-la es reconeix.
    compte_contrapart_id BIGINT REFERENCES accounts(id) ON DELETE SET NULL,
    hash_verificacio VARCHAR(64), -- Per evitar duplicats
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    -- Quan va decidir l'usuari la categoria. NULL = la va posar la IA i ningú no l'ha
    -- mirada. La importació recorda el que s'ha decidit per a cada comerç.
    categoria_decidida TIMESTAMP,

    -- Columnes per compatibilitat amb el front actual
    categoria VARCHAR(100),
    empresa VARCHAR(255),

    CONSTRAINT transactions_hash_compte_key UNIQUE (hash_verificacio, account_id)
);

-- Parts d'un moviment dividit.
-- Una mateixa línia de l'extracte pot ser diverses coses alhora: la
-- transferència a Trade Republic porta estalvi, la devolució d'un préstec, el
-- que es guarda per a l'assegurança i uns diners que no han de comptar. El
-- moviment no es toca —el saldo es mou un sol cop, pel total, i el hash segueix
-- identificant la línia—; les parts diuen com es reparteix. Quan n'hi ha,
-- manen elles: la categoria, l'exclòs i el deute del moviment deixen de comptar.
-- Han de sumar exactament l'import del moviment; ho comprova el backend.
CREATE TABLE IF NOT EXISTS transaction_parts (
    id BIGSERIAL PRIMARY KEY,
    transaction_id BIGINT NOT NULL REFERENCES transactions(id) ON DELETE CASCADE,
    import DECIMAL(15, 2) NOT NULL CHECK (import > 0),
    -- Sempre una fulla. Sense ON DELETE: esborrar una categoria amb parts es
    -- rebutja abans, com amb els moviments.
    category_id BIGINT NOT NULL REFERENCES categories(id),
    exclos_pressupost BOOLEAN NOT NULL DEFAULT FALSE,
    deute_id BIGINT REFERENCES debts(id) ON DELETE SET NULL,
    descripcio TEXT
);
CREATE INDEX IF NOT EXISTS transaction_parts_transaction_idx ON transaction_parts (transaction_id);

-- Taula de Pressupostos
CREATE TABLE IF NOT EXISTS budgets (
    id BIGSERIAL PRIMARY KEY,
    category_id BIGINT REFERENCES categories(id) ON DELETE CASCADE,
    quantitat_limit DECIMAL(15, 2) NOT NULL,
    -- Percentatge del sou assignat a la categoria. Si està informat, mana
    -- sobre quantitat_limit: el sostre es recalcula si canvia el sou.
    percentatge DECIMAL(5, 2) CHECK (percentatge IS NULL OR (percentatge >= 0 AND percentatge <= 100)),
    periode_inici DATE NOT NULL,
    periode_fi DATE NOT NULL,
    actiu BOOLEAN DEFAULT TRUE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Taula de Metes Financeres
CREATE TABLE IF NOT EXISTS financial_goals (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(150) NOT NULL,
    descripcio TEXT,
    quantitat_objectiu DECIMAL(15, 2) NOT NULL,
    quantitat_actual DECIMAL(15, 2) DEFAULT 0.00,
    data_objectiu DATE,
    completat BOOLEAN DEFAULT FALSE,
    account_id BIGINT REFERENCES accounts(id) ON DELETE SET NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Taula de Transaccions Recurrents
CREATE TABLE IF NOT EXISTS recurring_transactions (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(150) NOT NULL,
    category_id BIGINT REFERENCES categories(id),
    company_id BIGINT REFERENCES companies(id),
    import DECIMAL(15, 2) NOT NULL,
    tipus VARCHAR(20) CHECK (tipus IN ('EXPENSE', 'INCOME')) NOT NULL,
    frequencia VARCHAR(50) CHECK (frequencia IN ('DIARIA', 'SETMANAL', 'MENSUAL', 'TRIMESTRAL', 'ANUAL')) NOT NULL,
    proxima_data DATE NOT NULL,
    -- El dia del mes triat: el 31 de gener passa al 28 de febrer i torna al 31.
    -- NULL = el dia de proxima_data.
    dia_carrec INTEGER,
    account_id BIGINT REFERENCES accounts(id),
    activa BOOLEAN DEFAULT TRUE,
    descripcio TEXT,
    -- Període en què l'import compta. NULL a vigent_des_de = des de sempre;
    -- NULL a vigent_fins = encara vigent. Canviar un cost fix tanca la versió
    -- vella i n'obre una de nova, perquè els mesos passats no canviïn.
    vigent_des_de DATE,
    vigent_fins DATE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Taula de Transferències
CREATE TABLE IF NOT EXISTS transfers (
    id BIGSERIAL PRIMARY KEY,
    account_origen_id BIGINT REFERENCES accounts(id) ON DELETE CASCADE,
    account_desti_id BIGINT REFERENCES accounts(id) ON DELETE CASCADE,
    import DECIMAL(15, 2) NOT NULL,
    data DATE NOT NULL,
    descripcio TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Taula de Configuració
-- Faltava en aquest fitxer: la instal·lació existent la té perquè Hibernate
-- la va crear quan ddl-auto era "update". Amb ddl-auto=validate, una
-- instal·lació nova no arrencava perquè la taula no existia.
CREATE TABLE IF NOT EXISTS settings (
    id SERIAL PRIMARY KEY,
    user_name VARCHAR(255),
    user_email VARCHAR(255),
    currency VARCHAR(255),
    theme VARCHAR(255),
    notifications_expenses BOOLEAN,
    notifications_budget BOOLEAN,
    notifications_monthly BOOLEAN,
    -- Sou de referència sobre el qual s'apliquen els percentatges.
    expected_monthly_income DECIMAL(15, 2),
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    -- Idioma de la interfície (ca, es, pt, en); buit, el del navegador.
    language VARCHAR(5)
);

-- Sou d'un mes concret, quan no és el de sempre (paga extra, mes curt...).
-- Si un mes no hi surt, s'aplica el de settings.expected_monthly_income.
-- El període va com a text "YYYY-MM": "any" és paraula reservada de SQL i
-- dues columnes separades s'han de mantenir sincronitzades a cada consulta.
CREATE TABLE IF NOT EXISTS monthly_income (
    id BIGSERIAL PRIMARY KEY,
    periode VARCHAR(7) UNIQUE NOT NULL,
    import DECIMAL(15, 2) NOT NULL,
    notes TEXT
);

-- Regles que s'apliquen soles en importar un extracte.
-- Miren el concepte original i, si hi troben el seu patró, poden marcar el
-- moviment com a ja comptat i assignar-li categoria. S'apliquen a la pantalla
-- de revisió, on encara es pot desmarcar abans de confirmar.
CREATE TABLE IF NOT EXISTS import_rules (
    id BIGSERIAL PRIMARY KEY,
    -- Text a trobar dins del concepte, sense distingir majúscules.
    patro VARCHAR(255) NOT NULL,
    marca_exclos BOOLEAN NOT NULL DEFAULT TRUE,
    -- NULL = la regla no toca la categoria.
    categoria VARCHAR(100),
    -- Si el moviment és un traspàs, el compte de l'altre costat.
    compte_traspas_id BIGINT REFERENCES accounts(id) ON DELETE SET NULL,
    notes TEXT,
    activa BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Les sessions obertes: una fila cada vegada que s'entra. El token de la
-- cookie porta l'identificador (jti), i sense la fila no serveix: sortir o
-- tancar les altres sessions des de Configuració la tanca de debò.
CREATE TABLE IF NOT EXISTS sessions (
    -- L'identificador que porta el token: un UUID aleatori.
    id VARCHAR(36) PRIMARY KEY,
    -- El navegador i el sistema, per reconèixer-la a Configuració.
    user_agent VARCHAR(255),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_used_at TIMESTAMP WITH TIME ZONE NOT NULL,
    -- Quan caduca el token. Les caducades s'esborren soles cada hora.
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

-- La connexió amb els bancs (Enable Banking). Una fila per cada permís donat.
CREATE TABLE IF NOT EXISTS bank_connections (
    id BIGSERIAL PRIMARY KEY,
    banc VARCHAR(255) NOT NULL,
    pais VARCHAR(2) NOT NULL,
    -- El valor que ha de tornar amb el codi del banc. NULL un cop autoritzada.
    estat_pendent VARCHAR(36),
    -- La sessió d'Enable Banking. NULL mentre no s'ha autoritzat.
    sessio_id VARCHAR(255),
    -- Quan caduca el permís del banc (uns 180 dies).
    valid_fins TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Cada compte del banc i el compte de l'aplicació on van els seus moviments.
CREATE TABLE IF NOT EXISTS bank_accounts (
    id BIGSERIAL PRIMARY KEY,
    connexio_id BIGINT NOT NULL REFERENCES bank_connections(id) ON DELETE CASCADE,
    -- Canvia a cada autorització; l'identificador, no.
    uid VARCHAR(255) NOT NULL,
    identificador VARCHAR(255) UNIQUE NOT NULL,
    nom VARCHAR(255),
    -- Només les quatre últimes xifres.
    iban_final VARCHAR(4),
    moneda VARCHAR(5),
    -- NULL = encara no s'ha dit a quin compte va, i no es consulta.
    account_id BIGINT UNIQUE REFERENCES accounts(id) ON DELETE SET NULL,
    -- Els moviments d'abans d'aquest dia no es porten.
    des_de DATE,
    darrer_intent TIMESTAMP WITH TIME ZONE,
    actualitzat TIMESTAMP WITH TIME ZONE,
    -- LIMIT, EXPIRED o FAILED: per què ha fallat l'últim intent.
    error VARCHAR(20)
);

-- Cada línia que ha enviat el banc. Les desades i les descartades també s'hi
-- queden: sense això, esborrar un moviment el tornaria a portar l'endemà.
CREATE TABLE IF NOT EXISTS bank_lines (
    id BIGSERIAL PRIMARY KEY,
    bank_account_id BIGINT NOT NULL REFERENCES bank_accounts(id) ON DELETE CASCADE,
    -- El mateix hash que transactions.hash_verificacio.
    hash VARCHAR(255) NOT NULL,
    data DATE NOT NULL,
    tipus VARCHAR(20) NOT NULL,
    import DECIMAL(15, 2) NOT NULL,
    concepte TEXT,
    moneda VARCHAR(5),
    repeticio INTEGER,
    -- El que ha proposat la IA, per no tornar-li-ho a preguntar en revisar.
    empresa VARCHAR(255),
    categoria VARCHAR(100),
    descripcio TEXT,
    categoria_dubtosa BOOLEAN,
    -- PENDING (per revisar), SAVED o DISCARDED.
    estat VARCHAR(20) NOT NULL,
    UNIQUE (bank_account_id, hash)
);

-- Inserció de categories per defecte
--
-- Van en dos passos perquè les subcategories necessiten l'id del seu bloc, i
-- aquest s'assigna en inserir-lo. Mantenir-ho aquí i a
-- migrations/004_blocs_de_repartiment.sql és el preu de tenir una instal·lació
-- nova i una d'existent acabant igual.
-- Blocs de primer nivell. A un bloc, tipus_cost diu a quina secció del
-- repartiment va (FIXED, VARIABLE, SAVINGS o INCOME); a null, es dedueix de
-- les fulles.
INSERT INTO categories (nom, tipus_cost) VALUES
('Llar', 'FIXED'), ('Subscripcions', 'FIXED'), ('Assegurances i salut', 'FIXED'),
('Gastos compartits', 'VARIABLE'), ('Gast mensual', 'VARIABLE'),
-- Estalvi i inversió: el que s'aparta, no el que es gasta. Es reparteix del
-- mateix bot que els variables, però compta el que passa a un compte d'estalvi
-- o d'inversió. Estalvis es deia "Trade Republic", que és on són els diners i
-- no per a què són; Regals i altres és l'estalvi per a objectius.
('Estalvis', 'SAVINGS'), ('Regals i altres', 'SAVINGS'), ('Inversió', 'SAVINGS'),
('Deutes i préstecs', 'FIXED'),
('Ingressos', 'INCOME')
ON CONFLICT (nom) DO NOTHING;

-- Grups de segon nivell, que necessiten l'id del seu bloc.
INSERT INTO categories (nom, parent_id, tipus_cost)
SELECT sub.nom, (SELECT id FROM categories WHERE nom = sub.bloc), sub.natura
FROM (VALUES
    ('Fons d''inversió', 'Inversió', 'VARIABLE'),
    ('Inversió de risc', 'Inversió', 'VARIABLE')
) AS sub(nom, bloc, natura)
ON CONFLICT (nom) DO NOTHING;

-- A una fulla, en canvi, tipus_cost diu com es mesura: un fix pel prorrateig
-- del seu recurrent, un variable pel gasto real del mes. Per això dins d'un
-- bloc fix com "Llar" hi ha fulles variables: el lloguer no es mou, la llum sí.
INSERT INTO categories (nom, parent_id, tipus_cost)
SELECT sub.nom, (SELECT id FROM categories WHERE nom = sub.bloc), sub.natura
FROM (VALUES
    ('Casa', 'Llar', 'FIXED'), ('Internet', 'Llar', 'FIXED'),
    ('Llum', 'Llar', 'VARIABLE'), ('Aigua', 'Llar', 'VARIABLE'),
    ('Claude', 'Subscripcions', 'FIXED'), ('iCloud', 'Subscripcions', 'FIXED'),
    ('Amazon Prime', 'Subscripcions', 'FIXED'), ('Revolut', 'Subscripcions', 'FIXED'),
    ('Telèfon portuguès', 'Subscripcions', 'FIXED'),
    ('Assegurances', 'Assegurances i salut', 'FIXED'),
    ('Medicare', 'Assegurances i salut', 'FIXED'),

    ('Menjar i supermercat', 'Gast mensual', 'VARIABLE'),
    ('Bars i restaurants', 'Gast mensual', 'VARIABLE'),
    -- Separada del supermercat: la compra toca fer-la, demanar sopar es pot
    -- retallar, i amb totes dues al mateix sac el sostre no deia res.
    ('Delivery', 'Gast mensual', 'VARIABLE'),
    ('Transport', 'Gast mensual', 'VARIABLE'), ('Compres i roba', 'Gast mensual', 'VARIABLE'),
    ('Higiene i bellesa', 'Gast mensual', 'VARIABLE'),
    ('Salut i farmàcia', 'Gast mensual', 'VARIABLE'),
    ('Gimnàs i esport', 'Gast mensual', 'VARIABLE'),
    ('Cultura, oci i entreteniment', 'Gast mensual', 'VARIABLE'),
    ('Jocs de taula i videojocs', 'Gast mensual', 'VARIABLE'),
    ('Festa i alcohol', 'Gast mensual', 'VARIABLE'),
    ('Tecnologia', 'Gast mensual', 'VARIABLE'),
    ('Casa i mobiliari', 'Gast mensual', 'VARIABLE'),
    ('Mascotes', 'Gast mensual', 'VARIABLE'), ('Educació', 'Gast mensual', 'VARIABLE'),
    ('Regals i detalls', 'Regals i altres', 'VARIABLE'),
    -- On cauen els moviments sense categoria: ha de ser despesa, no estalvi.
    ('Altres', 'Gast mensual', 'VARIABLE'),
    ('Inversions', 'Fons d''inversió', 'VARIABLE'),
    -- Tornar un préstec és un compromís de cada mes, com un cost fix: les
    -- quotes pactades s'hi reserven soles. Deixar diners, en canvi, és puntual.
    ('Pagament de deutes', 'Deutes i préstecs', 'FIXED'),
    ('Préstecs fets', 'Deutes i préstecs', 'VARIABLE'),
    -- A les fulles d'ingrés, tipus_cost no vol dir res: no es prorrategen ni
    -- es comparen amb un sostre, es mesuren pel que hi ha entrat.
    ('Nòmina', 'Ingressos', NULL), ('Ingressos Altres', 'Ingressos', NULL),
    ('Regals i premis', 'Ingressos', NULL),
    -- Separades de la nòmina: un préstec eixampla el que es pot repartir aquell
    -- mes, però no és sou, i barrejat amb la resta no es distingiria.
    ('Préstecs rebuts', 'Ingressos', NULL), ('Cobrament de préstecs', 'Ingressos', NULL)
) AS sub(nom, bloc, natura)
ON CONFLICT (nom) DO NOTHING;

-- La cerca per significat (Spring AI, PgVectorStore). Cada fila és un text amb
-- el seu embedding: un moviment (metadata.kind = transaction) o un tros d'un
-- document (kind = document). Les dimensions són les de
-- spring.ai.google.genai.embedding.text.dimensions, i no hi ha cap entitat: hi
-- escriu Spring AI.
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS hstore;

CREATE TABLE IF NOT EXISTS vector_store (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    content TEXT,
    metadata JSON,
    embedding vector(768)
);

CREATE INDEX IF NOT EXISTS vector_store_embedding_idx
    ON vector_store USING hnsw (embedding vector_cosine_ops);

-- Inserció d'un compte principal per defecte
INSERT INTO accounts (nom, tipus, saldo_actual, color) VALUES
('Compte Principal', 'CORRIENTE', 0.00, '#4CAF50')
ON CONFLICT DO NOTHING;
