-- Les persones dels deutes, i marcar un deute com a pagat a mà.
--
-- Cada deute pot dir amb qui és (persona_id): els d'una mateixa persona es
-- veuen junts a Deutes, i una despesa compartida en crea un per persona. I es
-- pot donar per pagat sense cap moviment (saldat_a_ma): uns diners en efectiu,
-- o un deute que es dona per tancat.
--
-- Els deutes que ja hi ha es queden sense persona.
--
-- Es pot aplicar dues vegades: IF NOT EXISTS.
CREATE TABLE IF NOT EXISTS people (
    id BIGSERIAL PRIMARY KEY,
    nom VARCHAR(150) NOT NULL UNIQUE
);

ALTER TABLE debts ADD COLUMN IF NOT EXISTS persona_id BIGINT REFERENCES people(id) ON DELETE SET NULL;
ALTER TABLE debts ADD COLUMN IF NOT EXISTS saldat_a_ma DATE;
