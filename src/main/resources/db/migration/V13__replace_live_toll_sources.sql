-- Legacy imports are retained for audit, but are no longer trusted for display.
UPDATE toll_location
SET situation='DESCONHECIDO', updated_at=CURRENT_TIMESTAMP(3)
WHERE source IN ('ANTT','OSM');

-- These tables only supported the removed ANTT/Overpass live sync path.
DROP TABLE IF EXISTS toll_route_osm_sync;
DROP TABLE IF EXISTS toll_source_sync;
