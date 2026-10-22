-- Remove the demonstration operation while preserving configured user accounts.
DELETE FROM alert_history;
DELETE FROM trip_stop;
DELETE FROM fuel_record;
DELETE FROM maintenance_order;
DELETE FROM trip;
DELETE FROM driver;
DELETE FROM vehicle;
DELETE FROM operation_settings;
DELETE FROM operation_meta;
