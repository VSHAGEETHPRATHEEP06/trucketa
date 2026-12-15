-- Fix and stop-event history (ADR 0014). Positions are geography, so distances come out in metres.
CREATE EXTENSION IF NOT EXISTS postgis;

-- Every fix once, partitioned by UTC day of device time. The application creates a day's partition when the day's
-- first fix arrives, and drops it once the day is past retention. There is no default partition: a fix with no
-- partition to go to fails, instead of landing where retention never looks.
CREATE TABLE fix (
    device_time   timestamptz            NOT NULL,
    truck_id      text                   NOT NULL,
    ping_id       text                   NOT NULL,
    route_id      text                   NOT NULL,
    received_time timestamptz            NOT NULL,
    position      geography(Point, 4326) NOT NULL,
    speed_mps     double precision,
    heading_deg   double precision,
    accuracy_m    double precision,
    -- The same truck, pingId and device time is the same fix (ADR 0013), so a resend is stored once.
    -- A partitioned table's key must include the partition column, and this one does.
    PRIMARY KEY (device_time, truck_id, ping_id)
) PARTITION BY RANGE (device_time);

-- A route's fixes in order: what travel times are computed from.
CREATE INDEX fix_route_time ON fix (route_id, device_time);

-- Every stop-state change once. Arrivals and departures are what an ETA is scored against.
CREATE TABLE stop_event (
    event_id        text             PRIMARY KEY, -- the same for the same transition, so a repeat is stored once
    route_id        text             NOT NULL,
    truck_id        text             NOT NULL,
    plan_version    integer          NOT NULL,
    stop_id         text             NOT NULL,
    sequence        integer          NOT NULL,
    state           text             NOT NULL,    -- a StopState symbol; text, so a new symbol needs no migration
    previous_state  text             NOT NULL,
    event_time      timestamptz      NOT NULL,
    confirmed_time  timestamptz      NOT NULL,
    distance_m      double precision NOT NULL,
    dwell_seconds   double precision NOT NULL,
    fix_count       integer          NOT NULL,
    max_speed_mps   double precision NOT NULL,
    out_of_sequence boolean          NOT NULL,
    from_backlog    boolean          NOT NULL,
    detector        text             NOT NULL
);

-- A day's events, and the retention delete.
CREATE INDEX stop_event_time ON stop_event (event_time);
