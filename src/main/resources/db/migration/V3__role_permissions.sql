CREATE TABLE role_permissions (
  id TINYINT NOT NULL PRIMARY KEY,
  permissions_json TEXT NOT NULL
);

INSERT INTO role_permissions(id, permissions_json) VALUES (1, '{}');
