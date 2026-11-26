CREATE TABLE toll_source_sync (
  source VARCHAR(80) NOT NULL PRIMARY KEY,
  last_attempt_at TIMESTAMP(3) NOT NULL,
  last_success_at TIMESTAMP(3) NULL,
  last_issue VARCHAR(1000) NULL
);
