ALTER TABLE vehicle ADD COLUMN axle_count INT NULL;

-- Route plans now belong to an operational trip. Keep the textual link stable
-- while OperationRepository replaces the operational snapshot transactionally.
ALTER TABLE route_plan DROP FOREIGN KEY fk_route_trip;

ALTER TABLE route_plan MODIFY vehicle_type VARCHAR(80) NOT NULL DEFAULT 'UNSPECIFIED';
ALTER TABLE route_plan MODIFY toll_billing_type VARCHAR(12) NOT NULL DEFAULT 'NORMAL';
ALTER TABLE route_plan MODIFY axle_count INT NOT NULL DEFAULT 0;
ALTER TABLE route_toll MODIFY price_status VARCHAR(24) NOT NULL;

UPDATE route_plan SET toll_status='LEGACY_UNVERIFIED'
WHERE toll_status IN ('CONFIRMED','PARTIAL','NO_TOLLS','STALE','PENDING');

UPDATE route_toll SET source='LEGACY_UNVERIFIED', price_status='LEGACY_UNVERIFIED';
UPDATE route_toll SET is_current=FALSE;
UPDATE toll_price_history SET source='LEGACY_UNVERIFIED';
