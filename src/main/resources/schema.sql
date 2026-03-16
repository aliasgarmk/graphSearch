-- ============================================================
-- Graph Search — PostgreSQL schema
-- ============================================================

-- Stemmed word nodes
CREATE TABLE IF NOT EXISTS graph_node (
    id   SERIAL PRIMARY KEY,
    word VARCHAR(255) NOT NULL,
    CONSTRAINT uq_graph_node_word UNIQUE (word)
);

-- Directed bigram edges with co-occurrence weight
CREATE TABLE IF NOT EXISTS graph_edge (
    id           SERIAL PRIMARY KEY,
    from_node_id INTEGER NOT NULL REFERENCES graph_node (id) ON DELETE CASCADE,
    to_node_id   INTEGER NOT NULL REFERENCES graph_node (id) ON DELETE CASCADE,
    weight       INTEGER NOT NULL DEFAULT 1,
    CONSTRAINT uq_graph_edge UNIQUE (from_node_id, to_node_id)
);

-- Map from original (surface-form) word to its stemmed node
CREATE TABLE IF NOT EXISTS word_map (
    id            SERIAL PRIMARY KEY,
    original_word VARCHAR(255) NOT NULL,
    node_id       INTEGER NOT NULL REFERENCES graph_node (id) ON DELETE CASCADE,
    CONSTRAINT uq_word_map_original UNIQUE (original_word)
);

-- Detected prefixes and postfixes
CREATE TABLE IF NOT EXISTS affix (
    id    SERIAL PRIMARY KEY,
    value VARCHAR(50)  NOT NULL,
    type  VARCHAR(10)  NOT NULL CHECK (type IN ('PREFIX', 'POSTFIX')),
    CONSTRAINT uq_affix UNIQUE (value, type)
);

-- Source documents (one row per ingested file)
CREATE TABLE IF NOT EXISTS document (
    id       SERIAL PRIMARY KEY,
    filename VARCHAR(500)  NOT NULL,
    filepath VARCHAR(1000) NOT NULL,
    CONSTRAINT uq_document_path UNIQUE (filepath)
);

-- Per-document stem frequency and pre-computed snippet (drives search result ranking)
CREATE TABLE IF NOT EXISTS word_occurrence (
    id          SERIAL PRIMARY KEY,
    node_id     INTEGER NOT NULL REFERENCES graph_node (id) ON DELETE CASCADE,
    document_id INTEGER NOT NULL REFERENCES document   (id) ON DELETE CASCADE,
    frequency   INTEGER NOT NULL DEFAULT 1,
    snippet     TEXT,
    CONSTRAINT uq_word_doc UNIQUE (node_id, document_id)
);

-- Schema migrations (idempotent — safe to run on existing databases)
ALTER TABLE word_occurrence ADD COLUMN IF NOT EXISTS snippet TEXT;

-- Indexes for common access patterns
CREATE INDEX IF NOT EXISTS idx_graph_edge_from    ON graph_edge     (from_node_id);
CREATE INDEX IF NOT EXISTS idx_graph_edge_to      ON graph_edge     (to_node_id);
CREATE INDEX IF NOT EXISTS idx_word_map_node      ON word_map       (node_id);
CREATE INDEX IF NOT EXISTS idx_affix_type         ON affix          (type);
CREATE INDEX IF NOT EXISTS idx_word_occ_node      ON word_occurrence(node_id);
CREATE INDEX IF NOT EXISTS idx_word_occ_document  ON word_occurrence(document_id);
