#!/bin/bash
# Creates TruckETA's topics that do not exist yet (ADR 0008). kafka-init runs it in docker-compose.yml; in AWS, a
# one-off ECS task that Terraform starts runs it (deploy/aws/stack/kafka.tf).
#
# Every route topic is keyed by routeId with the same partition count, so they stay co-partitioned for joins
# (ADR 0004). Compacted topics keep the latest value per key. segment-travel-times is keyed by segment and has one
# partition: every tracking-streams instance reads all of it as a global table, which needs the topic to exist
# before it starts (ADR 0015).
#
#   KAFKA_BOOTSTRAP_SERVERS  the brokers
#   REPLICATION_FACTOR       1 for the one local broker (the default); 2 in AWS
#   KAFKA_SECURITY_PROTOCOL  PLAINTEXT locally (the default); SSL in AWS
set -euo pipefail

client=$(mktemp)
echo "security.protocol=${KAFKA_SECURITY_PROTOCOL:-PLAINTEXT}" > "$client"

topics() {
    /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$KAFKA_BOOTSTRAP_SERVERS" --command-config "$client" "$@"
}

create() {
    topics --create --if-not-exists --replication-factor "${REPLICATION_FACTOR:-1}" --topic "$@"
}

create gps-raw --partitions 6 --config retention.ms=604800000
create route-positions --partitions 6 --config cleanup.policy=compact
create route-plans --partitions 6 --config cleanup.policy=compact
create route-progress --partitions 6 --config cleanup.policy=compact
create stop-events --partitions 6 --config retention.ms=604800000
create segment-travel-times --partitions 1 --config cleanup.policy=compact
create notifications --partitions 6 --config retention.ms=604800000
topics --describe --topic gps-raw,route-positions,route-plans,route-progress,stop-events,segment-travel-times,notifications
