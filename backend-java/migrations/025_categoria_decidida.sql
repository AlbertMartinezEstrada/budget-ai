-- Quan va decidir l'usuari la categoria d'un moviment.
--
-- La importació recorda què hi va posar per a cada comerç. Ha de distingir el que
-- va decidir ell del que va posar sola la IA: si aprengués d'ella mateixa, un
-- error es repetiria sempre. NULL = no ho ha mirat ningú.
--
-- El que ja hi ha desat va passar per la revisió o es va apuntar a mà, i compta
-- com a decidit quan es va crear. Només el primer cop: repetir-ho marcaria com a
-- decidit el que després hagi classificat la IA.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = current_schema()
                     AND table_name = 'transactions' AND column_name = 'categoria_decidida') THEN
        ALTER TABLE transactions ADD COLUMN categoria_decidida TIMESTAMP;
        UPDATE transactions SET categoria_decidida = created_at;
    END IF;
END $$;
