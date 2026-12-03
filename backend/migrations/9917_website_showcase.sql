-- M14.4: before/after photo pairs for the website's 청소 전/후 slider. Both files are our own uploads (EXIF and GPS
-- removed); only pairs marked shown are served without a signature. Retention keeps a file while a row names it.
CREATE TABLE IF NOT EXISTS website_showcase (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    before_file TEXT NOT NULL,
    after_file TEXT NOT NULL,
    width INT NOT NULL,
    height INT NOT NULL,
    caption_ko TEXT NOT NULL DEFAULT '',
    caption_en TEXT NOT NULL DEFAULT '',
    shown BOOLEAN NOT NULL DEFAULT FALSE,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
