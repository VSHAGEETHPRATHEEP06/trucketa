-- Time really spent at stops against the plan, per local day (ADR 0016): the departures of the day whose stop had a
-- planned dwell, their total time at the stops, and their total planned dwell. Days rolled up before this was added
-- count no visits, until they are rolled up again.
ALTER TABLE travel_times.rollup
    ADD COLUMN stop_visits           bigint           NOT NULL DEFAULT 0,
    ADD COLUMN dwell_seconds         double precision NOT NULL DEFAULT 0,
    ADD COLUMN planned_dwell_seconds double precision NOT NULL DEFAULT 0;
