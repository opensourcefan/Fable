-- Additive hot-query indexes (Train 3 / Audit C02-08).
-- All column lengths verified within MariaDB InnoDB utf8mb4 3072-byte key limit
-- (series_name was widened to VARCHAR(1000) in V19, so a 255-char prefix is used).

CREATE INDEX IF NOT EXISTS idx_book_file_current_hash
    ON book_file (current_hash);

CREATE INDEX IF NOT EXISTS idx_book_file_type_isbook_book
    ON book_file (book_type, is_book, book_id);

CREATE INDEX IF NOT EXISTS idx_book_embeddings_user_book_model
    ON book_embeddings (user_id, book_id, embedding_model);

CREATE INDEX IF NOT EXISTS idx_book_metadata_series
    ON book_metadata (series_name(255), series_number);

CREATE INDEX IF NOT EXISTS idx_book_metadata_isbn13
    ON book_metadata (isbn_13);

CREATE INDEX IF NOT EXISTS idx_book_metadata_isbn10
    ON book_metadata (isbn_10);

CREATE INDEX IF NOT EXISTS idx_book_staged_library_completed
    ON book (staged, library_id, staging_completed_at);

CREATE INDEX IF NOT EXISTS idx_book_cover_hash
    ON book (book_cover_hash);

CREATE INDEX IF NOT EXISTS idx_metadata_proposal_book_status
    ON metadata_fetch_proposals (book_id, status);
