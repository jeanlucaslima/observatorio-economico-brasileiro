-- The last day of a period that a series' values depend on, if that is not the whole period: `07-01` in a year, or `15` in a month.
ALTER TABLE series ADD COLUMN measured_through text;
