-- The exact raw facts sent to the fraud service for this payment (JSON, no names or UPI IDs).
-- Once a reviewer resolves the case, features + verdict become a labelled example for retraining,
-- with the features as they were at payment time, not recomputed later.
ALTER TABLE transactions ADD COLUMN fraud_features VARCHAR(2000);
