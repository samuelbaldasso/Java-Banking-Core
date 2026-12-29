-- A balance adds up many entries, so it needs more digits than a single entry
ALTER TABLE balance_snapshots
    ALTER COLUMN balance_amount TYPE DECIMAL(38, 4);
