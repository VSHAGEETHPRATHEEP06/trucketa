-- The plan's dwell at the stop, on stop events from ADR 0016 on, so the time really spent at a stop can be compared
-- with the plan. Null in events from before it was added.
ALTER TABLE stop_event ADD COLUMN planned_dwell_seconds integer;
