-- Older republish requests could specify unregistered feed names. Keep the first story per posting and feed.
WITH ranked_stories AS (
    SELECT id, row_number() OVER (PARTITION BY node_id, feed_name, entry_id ORDER BY created_at, id) AS position
    FROM stories
    WHERE story_type = 0 AND entry_id IS NOT NULL AND feed_name IN ('favorites', 'read-later')
)
DELETE FROM stories WHERE id IN (SELECT id FROM ranked_stories WHERE position > 1);

CREATE UNIQUE INDEX stories_distinct_posting_idx ON stories(node_id, feed_name, entry_id)
    WHERE story_type = 0 AND feed_name IN ('favorites', 'read-later');
