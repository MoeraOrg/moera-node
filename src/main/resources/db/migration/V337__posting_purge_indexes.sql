CREATE INDEX IF NOT EXISTS entry_attachments_lease_id_idx ON entry_attachments(media_file_lease_id);
CREATE INDEX IF NOT EXISTS public_pages_entry_id_idx ON public_pages(entry_id);
CREATE INDEX IF NOT EXISTS reminders_story_id_idx ON reminders(story_id);
CREATE INDEX IF NOT EXISTS media_leases_entry_id_idx ON media_leases(entry_id);

-- V280 created this index on media_leases(id), which already has a primary key.
DROP INDEX IF EXISTS entry_attachments_media_file_lease_id_idx;
