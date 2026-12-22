-- La cerca per significat: els embeddings dels moviments i dels documents.
--
-- Fa falta la imatge pgvector/pgvector:pg17 (docker-compose.yml). És el mateix
-- PostgreSQL 17 amb l'extensió, i el volum de dades serveix tal com està; però
-- el contenidor s'ha de tornar a crear abans d'aplicar això:
--   docker compose up -d db
--
-- La taula comença buida: els moviments que ja hi ha els hi posa el backend
-- quan arrenca, si té clau de Gemini.
--
-- Es pot aplicar dues vegades: IF NOT EXISTS.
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
