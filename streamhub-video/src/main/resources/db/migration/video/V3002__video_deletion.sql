-- MySQL names V3001's unnamed status constraint video_info_chk_1.
-- A deleted work retains its own event for delivery retries. Other works can still reuse its media.
ALTER TABLE video_info
    DROP CHECK video_info_chk_1,
    ADD CONSTRAINT chk_video_status CHECK (status IN ('UPLOADING','TRANSCODING','PUBLISHED','FAILED','DELETED')),
    ADD COLUMN deleted_at DATETIME(3);
