ALTER TABLE stories
    ADD read_later_story_id uuid REFERENCES stories(id) ON UPDATE CASCADE ON DELETE SET NULL,
    ADD read_later_saved_at timestamp without time zone;

CREATE INDEX stories_read_later_story_idx ON stories(read_later_story_id)
    WHERE read_later_story_id IS NOT NULL;
