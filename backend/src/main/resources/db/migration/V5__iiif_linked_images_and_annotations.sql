ALTER TABLE iiif_import_jobs ADD COLUMN image_mode character varying(16) DEFAULT 'DOWNLOAD' NOT NULL;
ALTER TABLE iiif_import_jobs ADD COLUMN annotation_source character varying(16) DEFAULT 'NONE' NOT NULL;
ALTER TABLE iiif_runtime_settings ADD COLUMN linked_images_enabled boolean DEFAULT false NOT NULL;
ALTER TABLE iiif_runtime_settings ADD COLUMN linked_images_allowed_hosts text;
ALTER TABLE team_workspaces ADD COLUMN allow_linked_remote_images boolean DEFAULT true NOT NULL;
ALTER TABLE personal_workspaces ADD COLUMN allow_linked_remote_images boolean DEFAULT true NOT NULL;
ALTER TABLE page_images ADD COLUMN source_kind character varying(16) DEFAULT 'MANAGED' NOT NULL;
ALTER TABLE page_images ADD COLUMN remote_url text;
ALTER TABLE page_images ADD COLUMN remote_service_url text;
ALTER TABLE page_images ADD COLUMN remote_service_version character varying(8);
ALTER TABLE page_images ADD COLUMN width integer;
ALTER TABLE page_images ADD COLUMN height integer;
ALTER TABLE page_images ALTER COLUMN file_path DROP NOT NULL;
ALTER TABLE page_images ADD CONSTRAINT page_images_source_kind_check CHECK (
    (source_kind = 'MANAGED' AND file_path IS NOT NULL)
    OR (source_kind = 'REMOTE' AND remote_url IS NOT NULL AND width IS NOT NULL AND height IS NOT NULL)
);
