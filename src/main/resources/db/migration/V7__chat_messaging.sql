CREATE TABLE chat_conversation (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  conversation_type VARCHAR(12) NOT NULL,
  channel_key VARCHAR(32) NULL,
  direct_user_low_id BIGINT NULL,
  direct_user_high_id BIGINT NULL,
  created_by BIGINT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT uq_chat_channel UNIQUE (channel_key),
  CONSTRAINT uq_chat_direct_pair UNIQUE (direct_user_low_id, direct_user_high_id),
  CONSTRAINT fk_chat_created_by FOREIGN KEY (created_by) REFERENCES app_user(id) ON DELETE SET NULL,
  CONSTRAINT fk_chat_direct_low FOREIGN KEY (direct_user_low_id) REFERENCES app_user(id) ON DELETE SET NULL,
  CONSTRAINT fk_chat_direct_high FOREIGN KEY (direct_user_high_id) REFERENCES app_user(id) ON DELETE SET NULL,
  INDEX idx_chat_conversation_type (conversation_type)
);

CREATE TABLE chat_participant (
  conversation_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  joined_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  last_read_message_id BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (conversation_id, user_id),
  CONSTRAINT fk_chat_participant_conversation FOREIGN KEY (conversation_id) REFERENCES chat_conversation(id) ON DELETE CASCADE,
  CONSTRAINT fk_chat_participant_user FOREIGN KEY (user_id) REFERENCES app_user(id) ON DELETE CASCADE,
  INDEX idx_chat_participant_user (user_id, conversation_id)
);

CREATE TABLE chat_message (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT NOT NULL,
  sender_id BIGINT NULL,
  sender_email VARCHAR(254) NOT NULL,
  sender_role VARCHAR(32) NOT NULL,
  content VARCHAR(4000) NOT NULL,
  client_message_id CHAR(36) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT uq_chat_message_client_id UNIQUE (sender_id, client_message_id),
  CONSTRAINT fk_chat_message_conversation FOREIGN KEY (conversation_id) REFERENCES chat_conversation(id) ON DELETE CASCADE,
  CONSTRAINT fk_chat_message_sender FOREIGN KEY (sender_id) REFERENCES app_user(id) ON DELETE SET NULL,
  INDEX idx_chat_message_history (conversation_id, id),
  INDEX idx_chat_message_sender (sender_id, created_at)
);
