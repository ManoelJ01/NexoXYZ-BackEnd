-- A vehicle without telematics has no current coordinates. Keep existing
-- values intact while allowing new records to represent an unknown location.
ALTER TABLE vehicle MODIFY lat DECIMAL(11,7) NULL;
ALTER TABLE vehicle MODIFY lng DECIMAL(11,7) NULL;
