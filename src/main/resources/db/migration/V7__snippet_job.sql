-- Los trabajos en segundo plano de un snippet, de cualquier tipo.
--
-- V6 creó esta misma tabla para un solo tipo (correr los tests, #38). El linteo automático (#36) y el
-- formateo automático (#37) necesitan exactamente lo mismo —estado, intentos y lease por snippet— así
-- que en vez de una tabla por tipo, el tipo pasa a ser parte de la clave.
--
-- Sigue siendo la fuente de verdad, no el stream: la librería de la cátedra confirma cada mensaje al
-- entregarlo (`receiveAutoAck`), así que un consumidor que se cae no lo recupera. Lo que quedó sin
-- hacer se sabe mirando acá.
CREATE TABLE snippet_job (
    snippet_id UUID        NOT NULL REFERENCES snippets (id) ON DELETE CASCADE,
    -- TESTS: correr los tests del snippet (#38). LINT: volver a lintearlo (#36). FORMAT: formatearlo (#37)
    kind       VARCHAR(20) NOT NULL CHECK (kind IN ('TESTS', 'LINT', 'FORMAT')),
    -- QUEUED: encolado, nadie lo tomó. RUNNING: un consumidor lo está haciendo.
    -- FINISHED: hecho. FAILED: se agotaron los intentos y no se reintenta más.
    status     VARCHAR(20) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'FINISHED', 'FAILED')),
    attempts   INT         NOT NULL DEFAULT 0,
    -- Cuándo lo tomó un consumidor. Es el lease: un RUNNING más viejo que el límite es un consumidor
    -- que se murió, no uno trabajando
    started_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL,
    -- Un trabajo por tipo y por snippet: encolar dos veces el mismo es el mismo trabajo, no dos
    PRIMARY KEY (snippet_id, kind)
);

-- Los trabajos de V6 eran todos de tests
INSERT INTO snippet_job (snippet_id, kind, status, attempts, started_at, updated_at)
SELECT snippet_id, 'TESTS', status, attempts, started_at, updated_at
FROM snippet_test_run;

DROP TABLE snippet_test_run;

-- El barrido que vuelve a encolar lo que quedó a medias: los busca por antigüedad del lease
CREATE INDEX snippet_job_a_medias_idx ON snippet_job (started_at)
    WHERE status IN ('QUEUED', 'RUNNING');
