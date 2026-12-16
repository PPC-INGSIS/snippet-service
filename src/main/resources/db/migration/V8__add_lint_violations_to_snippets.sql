ALTER TABLE snippets
    ADD COLUMN lint_violations JSONB NOT NULL DEFAULT '[]';

UPDATE snippets SET lint_status = 'PENDING';

INSERT INTO snippet_job (snippet_id, kind, status, attempts, started_at, updated_at)
SELECT id, 'LINT', 'QUEUED', 0, NULL, now() - INTERVAL '1 day'
FROM snippets
ON CONFLICT (snippet_id, kind) DO UPDATE
    SET status     = EXCLUDED.status,
        attempts   = EXCLUDED.attempts,
        started_at = EXCLUDED.started_at,
        updated_at = EXCLUDED.updated_at;
