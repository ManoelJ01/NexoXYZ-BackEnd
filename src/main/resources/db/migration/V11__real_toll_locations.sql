CREATE TABLE toll_location (
  id CHAR(36) NOT NULL PRIMARY KEY,
  name VARCHAR(255) NOT NULL,
  road VARCHAR(80) NULL,
  km VARCHAR(40) NULL,
  uf CHAR(2) NULL,
  municipality VARCHAR(160) NULL,
  sphere VARCHAR(16) NULL,
  concessionaire VARCHAR(180) NULL,
  latitude DECIMAL(10,7) NULL,
  longitude DECIMAL(10,7) NULL,
  geolocation_status VARCHAR(16) NOT NULL,
  direction VARCHAR(120) NULL,
  situation VARCHAR(16) NOT NULL,
  inactivation_date DATE NULL,
  category1_tariff DECIMAL(10,2) NULL,
  source VARCHAR(80) NOT NULL,
  source_url VARCHAR(1000) NOT NULL,
  external_source_id VARCHAR(255) NOT NULL,
  collected_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  CONSTRAINT uq_toll_source_external UNIQUE (source, external_source_id),
  INDEX idx_toll_location_lat_lng (latitude, longitude),
  INDEX idx_toll_location_status (situation, uf),
  CONSTRAINT chk_toll_sphere CHECK (sphere IS NULL OR sphere IN ('FEDERAL','ESTADUAL','MUNICIPAL','PRIVADA')),
  CONSTRAINT chk_toll_situation CHECK (situation IN ('ATIVO','INATIVO','DESCONHECIDO'))
  ,CONSTRAINT chk_toll_geolocation CHECK (geolocation_status IN ('CONFIRMADA','PENDENTE'))
);

CREATE TABLE toll_route_osm_sync (
  route_id CHAR(36) NOT NULL PRIMARY KEY,
  geometry_hash CHAR(64) NOT NULL,
  synced_at TIMESTAMP(3) NOT NULL
);

