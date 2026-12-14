ALTER TABLE initial_recommendations
    ADD COLUMN language varchar(2),
    DROP COLUMN deadline;

CREATE INDEX initial_recommendations_language_created_at_idx
    ON initial_recommendations(language, created_at DESC, id DESC);
