ALTER TABLE stories
    ADD reminder_step integer,
    ADD last_reminded_at timestamp without time zone,
    ADD next_reminder_at timestamp without time zone;

CREATE INDEX stories_next_reminder_idx ON stories(node_id, next_reminder_at, moment)
    WHERE next_reminder_at IS NOT NULL;

-- A null step marks a save whose first reminder has not been scheduled yet.
CREATE INDEX stories_unscheduled_idx ON stories(node_id, moment)
    WHERE feed_name = 'read-later' AND reminder_step IS NULL;
