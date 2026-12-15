-- Travel-time history by day (ADR 0015), kept by the travel-times job in its own schema. The history service drops
-- fixes after 14 days; these summaries are what a model of the last 4 weeks is built from.

-- The traversals of one local day, per tile and hour bucket, as a pace histogram. Histograms add up, so a model
-- sums the days it uses.
CREATE TABLE travel_times.tile_day (
    day        date             NOT NULL, -- local date, in the job's time zone
    segment_id text             NOT NULL, -- the tile, zoom/x/y: the key it is published under
    bucket     smallint         NOT NULL, -- HourBucket: 0 to 23 the hours of a weekday, 24 to 47 of a weekend day
    traversals bigint           NOT NULL,
    seconds    double precision NOT NULL, -- total time of the traversals
    metres     double precision NOT NULL, -- and their total distance, for the mean pace
    bins       integer[]        NOT NULL, -- traversals per pace bin: 64 bins, log-spaced from 20 to 3,600 s/km
    PRIMARY KEY (day, segment_id, bucket),
    CHECK (bucket BETWEEN 0 AND 47),
    CHECK (cardinality(bins) = 64)
);

-- Which days have been rolled up, and when. A day rolled up before its late uploads were in is rolled up again.
CREATE TABLE travel_times.rollup (
    day          date        PRIMARY KEY,
    rolled_up_at timestamptz NOT NULL,
    routes       integer     NOT NULL,
    fixes        bigint      NOT NULL,
    traversals   bigint      NOT NULL
);
