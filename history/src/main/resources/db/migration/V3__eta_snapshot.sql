-- The ETAs tracking-streams gave every stop still ahead, from route-progress: the first progress of each minute of
-- device time, per route (ADR 0017). With the arrivals in stop_event, they are what the travel-times job calibrates
-- delivery windows on, and what it scores the windows it published against.
CREATE TABLE eta_snapshot (
    route_id             text        NOT NULL,
    stop_id              text        NOT NULL,
    minute               timestamptz NOT NULL, -- device_time to the minute: one snapshot per route and minute
    plan_version         integer     NOT NULL,
    device_time          timestamptz NOT NULL, -- when the ETAs were made
    eta                  timestamptz,          -- the naive ETA
    history_eta          timestamptz,
    window_start         timestamptz,
    window_end           timestamptz,
    travel_times_version text,
    PRIMARY KEY (route_id, stop_id, minute)
);

-- A day's snapshots, and the retention delete.
CREATE INDEX eta_snapshot_time ON eta_snapshot (device_time);
