ALTER TABLE page_text_content ADD COLUMN element_kind character varying(16);
ALTER TABLE page_text_content ADD COLUMN element_id character varying(255);
ALTER TABLE page_text_content ADD COLUMN confidence double precision;
ALTER TABLE page_text_content ADD CONSTRAINT page_text_content_element_kind_check CHECK (
    element_kind IS NULL OR element_kind IN ('PAGE', 'REGION', 'LINE', 'WORD', 'GLYPH')
);
CREATE INDEX idx_page_text_content_page_line ON page_text_content (page_id, text_line_id);
CREATE INDEX idx_page_text_content_legacy ON page_text_content (page_id) WHERE element_kind IS NULL;
