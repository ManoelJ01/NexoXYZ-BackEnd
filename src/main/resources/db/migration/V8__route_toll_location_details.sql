ALTER TABLE route_toll
  ADD COLUMN road_name VARCHAR(120) NULL;

ALTER TABLE route_toll
  ADD COLUMN location_name VARCHAR(180) NULL;
