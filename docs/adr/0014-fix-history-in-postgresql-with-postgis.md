# 14. Fix and stop-event history in PostgreSQL/PostGIS, with daily partitions

- Date: 2026-12-12
- Status: Accepted

## Context

Calibrated delivery windows (ADR 0010) are built from the past. Travel times per road segment come from old
fixes, and every window is scored against the real arrival, an `AT_STOP` event. Kafka keeps `gps-raw` and
`stop-events` for 7 days, and a topic cannot be queried by route, time or place.

The history has to:

- hold each fix and stop change once, although `gps-raw` holds device resends (ADR 0013), and any consumer can
  write a batch twice after a crash;
- answer spatial questions: which road segment a fix lies on, and how far apart two fixes are, in metres;
- forget: location history is personal data, so it is kept for a fixed time and then removed in bulk;
- keep up with the 5,000 fixes/s target, and run on a laptop as well as in AWS.

The official PostGIS images are published for amd64 only, so on Apple Silicon Docker runs them under emulation.

## Decision

- **PostgreSQL 17 with PostGIS 3.7**, written by a new service, `history`. Locally that is the
  `postgis/postgis:17-3.7` container; in AWS, RDS for PostgreSQL, which offers PostGIS.
- **A batch writer: at least once from Kafka, once in the tables.** A batch listener stores each poll (up to 500
  records) in one transaction, which the driver sends as multi-row inserts (`reWriteBatchedInserts`). The offsets
  are committed after it. Each table's primary key is the record's identity: device time, truck and `pingId` for a
  fix, as in ADR 0013, and the event id for a stop change. With `ON CONFLICT DO NOTHING`, a batch stored twice, or
  a resend however late, leaves the first copy as it was.
- **Positions are `geography(Point, 4326)`**, so distances come out in metres with no projection to choose.
- **One partition of `fix` per UTC day of device time**, named `fix_pYYYYMMDD`. The writer creates it when the
  day's first fix arrives. Creating or dropping a partition takes a transaction-scoped advisory lock, so two
  instances never race. It also sets a 5 s lock timeout: the DDL locks the whole table, and inserts must not queue
  behind it while it waits for a long read. There is no default partition: a fix for a day with no partition
  fails, instead of landing where retention never looks.
- **Retention drops whole days.** Every hour, each instance drops the partitions of the days before the retention
  period (14 days: today and the 14 days before it), and deletes those days' stop events. A fix from before the
  retention period is counted (`trucketa.history.fixes.too.old`), not stored.
- **A database outage stops only the writer.** A batch that cannot be stored is retried with back-off (2 s,
  growing to 30 s) until it can be. Its records wait in Kafka, which keeps them for 7 days. Tracking never reads
  the history.
- **The schema is a Flyway migration** in the service.
- **The official image stays, emulated on Apple Silicon.** Local use is light: 30 simulated trucks send 30
  fixes a second, and the emulated database stored about 4,000 a second when the history was rebuilt (below).
  The integration test takes 20 to 35 seconds, including the container start. CI runs on amd64, and RDS manages
  PostGIS itself, so nothing beyond a laptop runs emulated. A community multi-arch build would be one more image
  to trust and keep current, and installing PostGIS into the `postgres` image would be a Dockerfile to maintain.

## Alternatives considered

- **Kafka Connect with the JDBC sink:** a Connect cluster to run and monitor. The geography point, the daily
  partitions and the retention would still be custom code. A small Spring service with its own integration test is
  less to run.
- **TimescaleDB:** hypertables and retention policies would replace the partition code, but RDS does not offer
  it. It would mean running PostgreSQL ourselves, or another managed service.
- **Parquet files on S3, queried with Athena:** the cheapest for long history, but with no spatial index and no
  lookups by row, and the travel-time job wants SQL with PostGIS. A good archive if history is ever kept for
  months.
- **`DELETE` by age:** at the target rate, hundreds of millions of rows a day, all left for vacuum. Dropping a
  partition is a catalog change.
- **A default partition:** rows in it are never dropped, and creating the partition for a day that already has
  rows there means scanning it.
- **pg_partman, or a job that creates partitions ahead of time:** an extension or a job for what a few lines do
  on demand.
- **Store the fixes that tracking-streams kept:** there is no such topic (ADR 0013), and the writer has to be
  idempotent anyway, because of replays.

## Consequences

- Measured end to end on a laptop (2026-12-12): 30 simulated trucks for 12 minutes, with 5% of uploads resent.
  `gps-raw` held 23,093 records, and tracking-streams dropped 1,193 resends. The history stored exactly the other
  21,900 fixes, and all 396 stop changes. Delivering both topics again from the start changed neither table
  (same checksums). Rebuilt from Kafka into empty tables, they came back identical, at about 4,000 fixes/s.
- A fix takes 363 bytes on disk: 169 for the row, 111 for the primary key and 82 for the route index. The
  indexes are 55 to 62% full, because the fixes of many trucks, and late backlogs, arrive interleaved. At the
  5,000 fixes/s target sustained over a 10-hour day, that is 180 million fixes and about 65 GB a day: close to
  1 TB for the 15 days kept. If travel times do not need a fix every second, keeping one in five cuts that by
  five. The simulator's `pingId`s are UUIDs as text; if devices had to send UUIDs, a `uuid` column would save
  about 40 bytes per fix.
- A day's first batch waits for one `CREATE TABLE`. After a restart, each instance runs
  `CREATE TABLE IF NOT EXISTS` once for each day it sees, which is a no-op.
- Partition DDL locks the `fix` table. Behind a long query on `fix`, a new day's first batch can wait up to 5 s,
  fail and be retried; the hourly drop tries again an hour later.
- Retention is a setting (`trucketa.history.retention`, a period in days). A change applies at the next hourly
  run.
- Locally, PostgreSQL runs under emulation on Apple Silicon. If it ever limits a local run, the image is one line
  in `docker-compose.yml` and one in `HistoryIT`.
