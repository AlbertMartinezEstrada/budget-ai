-- La connexió amb els bancs (Enable Banking): els permisos, els comptes i les
-- línies que han arribat.
--
-- Es pot aplicar dues vegades: IF NOT EXISTS.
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
