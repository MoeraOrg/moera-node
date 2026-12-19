ALTER TABLE media_files
    ADD COLUMN recognition_e2_status smallint,
    ADD COLUMN recognition_e2_text text,
    ADD COLUMN recognition_e2_error_ratio float,
    ADD COLUMN recognition_e3_status smallint;

-- RecognitionStatus ordinals: UNKNOWN = 0, GOOD = 2.
UPDATE media_files
SET recognition_e2_status = CASE WHEN recognized_text IS NULL OR recognized_text = '' THEN 0 ELSE 2 END,
    recognition_e2_text = NULLIF(recognized_text, '')
WHERE recognized_at IS NOT NULL;
