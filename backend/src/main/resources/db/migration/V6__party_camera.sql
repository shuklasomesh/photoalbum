-- Party Camera: shots taken in the in-browser disposable camera "develop" later.
ALTER TABLE assets ADD COLUMN source TEXT NOT NULL DEFAULT 'upload' CHECK (source IN ('upload', 'camera'));
-- NULL = default rule (9:00 AM IST the morning after each shot). A value overrides it for the whole album.
ALTER TABLE albums ADD COLUMN reveal_at TIMESTAMPTZ;
CREATE INDEX idx_assets_camera_roll ON assets (album_id, guest_id) WHERE source = 'camera';

-- When a camera shot develops. Shots until 06:00 IST belong to "last night" and develop at 09:00 that morning.
CREATE FUNCTION camera_develops_at(shot_at TIMESTAMPTZ, album_reveal TIMESTAMPTZ) RETURNS TIMESTAMPTZ
LANGUAGE sql IMMUTABLE AS $$
  SELECT COALESCE(album_reveal,
    ((((shot_at AT TIME ZONE 'Asia/Kolkata') - interval '6 hours')::date + 1) + interval '9 hours') AT TIME ZONE 'Asia/Kolkata')
$$;
