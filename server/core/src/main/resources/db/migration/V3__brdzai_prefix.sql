-- Every brdzai object is prefixed brdzai_, so the database can be shared with other apps.
-- Tables and the indexes named in V1; Postgres's own constraint and sequence names: see db/vendor/postgresql.
ALTER TABLE work RENAME TO brdzai_work;
ALTER TABLE external_id RENAME TO brdzai_external_id;
ALTER TABLE holding RENAME TO brdzai_holding;
ALTER TABLE media_file RENAME TO brdzai_media_file;
ALTER TABLE image RENAME TO brdzai_image;
ALTER TABLE item_list RENAME TO brdzai_item_list;
ALTER TABLE list_item RENAME TO brdzai_list_item;
ALTER TABLE app_user RENAME TO brdzai_app_user;
ALTER TABLE api_token RENAME TO brdzai_api_token;
ALTER TABLE conversation RENAME TO brdzai_conversation;
ALTER TABLE message RENAME TO brdzai_message;
ALTER TABLE source_cache RENAME TO brdzai_source_cache;

ALTER INDEX work_norm_title_year RENAME TO brdzai_work_norm_title_year;
ALTER INDEX external_id_work RENAME TO brdzai_external_id_work;
ALTER INDEX holding_work RENAME TO brdzai_holding_work;
ALTER INDEX media_file_holding RENAME TO brdzai_media_file_holding;
ALTER INDEX image_work RENAME TO brdzai_image_work;
ALTER INDEX message_conversation RENAME TO brdzai_message_conversation;
