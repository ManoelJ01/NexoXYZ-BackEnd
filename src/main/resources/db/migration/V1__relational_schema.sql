CREATE TABLE IF NOT EXISTS app_user (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  email VARCHAR(254) NOT NULL UNIQUE,
  password_hash VARCHAR(100) NOT NULL,
  role VARCHAR(32) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE operation_meta (
  id TINYINT NOT NULL PRIMARY KEY,
  revision BIGINT NOT NULL,
  CONSTRAINT operation_meta_singleton CHECK (id = 1)
);

CREATE TABLE vehicle (
  id VARCHAR(64) NOT NULL PRIMARY KEY,
  position_index INT NOT NULL,
  plate VARCHAR(16) NOT NULL UNIQUE,
  model VARCHAR(150) NOT NULL,
  model_year INT NOT NULL,
  km DECIMAL(14,2) NOT NULL,
  fuel VARCHAR(40) NOT NULL,
  reference_kml DECIMAL(10,3) NOT NULL,
  status VARCHAR(40) NOT NULL,
  last_service_km DECIMAL(14,2) NOT NULL,
  interval_km DECIMAL(14,2) NOT NULL,
  city VARCHAR(120) NOT NULL,
  lat DECIMAL(11,7) NOT NULL,
  lng DECIMAL(11,7) NOT NULL,
  INDEX idx_vehicle_status (status)
);

CREATE TABLE driver (
  id VARCHAR(64) NOT NULL PRIMARY KEY,
  position_index INT NOT NULL,
  name VARCHAR(150) NOT NULL,
  document VARCHAR(40) NOT NULL UNIQUE,
  contact VARCHAR(100) NOT NULL,
  active BOOLEAN NOT NULL,
  vehicle_id VARCHAR(64) NULL,
  CONSTRAINT fk_driver_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicle(id),
  INDEX idx_driver_vehicle (vehicle_id)
);

CREATE TABLE trip (
  id VARCHAR(64) NOT NULL PRIMARY KEY,
  position_index INT NOT NULL,
  origin VARCHAR(150) NOT NULL,
  destination VARCHAR(150) NOT NULL,
  vehicle_id VARCHAR(64) NOT NULL,
  driver_id VARCHAR(64) NOT NULL,
  departure VARCHAR(40) NOT NULL,
  expected VARCHAR(40) NOT NULL,
  arrival VARCHAR(40) NOT NULL,
  start_km DECIMAL(14,2) NOT NULL,
  end_km DECIMAL(14,2) NOT NULL,
  status VARCHAR(40) NOT NULL,
  stopped_at VARCHAR(40) NOT NULL,
  consumed_liters DECIMAL(14,3) NOT NULL,
  tolls DECIMAL(14,2) NOT NULL,
  CONSTRAINT fk_trip_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicle(id),
  CONSTRAINT fk_trip_driver FOREIGN KEY (driver_id) REFERENCES driver(id),
  INDEX idx_trip_status_expected (status, expected),
  INDEX idx_trip_vehicle_departure (vehicle_id, departure),
  INDEX idx_trip_driver_status (driver_id, status)
);

CREATE TABLE trip_stop (
  trip_id VARCHAR(64) NOT NULL,
  position_index INT NOT NULL,
  started_at VARCHAR(40) NOT NULL,
  ended_at VARCHAR(40) NOT NULL,
  reason VARCHAR(255) NOT NULL,
  PRIMARY KEY (trip_id, position_index),
  CONSTRAINT fk_stop_trip FOREIGN KEY (trip_id) REFERENCES trip(id) ON DELETE CASCADE
);

CREATE TABLE fuel_record (
  id VARCHAR(64) NOT NULL PRIMARY KEY,
  position_index INT NOT NULL,
  vehicle_id VARCHAR(64) NOT NULL,
  recorded_at VARCHAR(40) NOT NULL,
  liters DECIMAL(14,3) NOT NULL,
  cost DECIMAL(14,2) NOT NULL,
  km DECIMAL(14,2) NOT NULL,
  fuel VARCHAR(40) NOT NULL,
  full_tank BOOLEAN NOT NULL,
  CONSTRAINT fk_fuel_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicle(id),
  INDEX idx_fuel_vehicle_date (vehicle_id, recorded_at)
);

CREATE TABLE maintenance_order (
  id VARCHAR(64) NOT NULL PRIMARY KEY,
  position_index INT NOT NULL,
  vehicle_id VARCHAR(64) NOT NULL,
  service_type VARCHAR(30) NOT NULL,
  description VARCHAR(1000) NOT NULL,
  service_date VARCHAR(40) NOT NULL,
  km DECIMAL(14,2) NOT NULL,
  cost DECIMAL(14,2) NOT NULL,
  status VARCHAR(40) NOT NULL,
  interval_km DECIMAL(14,2) NOT NULL,
  CONSTRAINT fk_maintenance_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicle(id),
  INDEX idx_maintenance_vehicle_status (vehicle_id, status),
  INDEX idx_maintenance_date (service_date)
);

CREATE TABLE alert_history (
  id VARCHAR(255) NOT NULL PRIMARY KEY,
  position_index INT NOT NULL,
  vehicle_id VARCHAR(64) NOT NULL,
  trip_id VARCHAR(64) NULL,
  kind VARCHAR(100) NOT NULL,
  severity VARCHAR(20) NOT NULL,
  problem VARCHAR(1000) NOT NULL,
  impact VARCHAR(1000) NOT NULL,
  owner_name VARCHAR(100) NOT NULL,
  recommended_action VARCHAR(1000) NOT NULL,
  resolved_at VARCHAR(40) NOT NULL,
  CONSTRAINT fk_alert_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicle(id),
  CONSTRAINT fk_alert_trip FOREIGN KEY (trip_id) REFERENCES trip(id),
  INDEX idx_alert_resolved (resolved_at)
);

CREATE TABLE operation_settings (
  id TINYINT NOT NULL PRIMARY KEY,
  stop_hours DECIMAL(10,2) NOT NULL,
  consumption_tolerance DECIMAL(10,2) NOT NULL,
  near_km DECIMAL(14,2) NOT NULL,
  CONSTRAINT operation_settings_singleton CHECK (id = 1)
);
