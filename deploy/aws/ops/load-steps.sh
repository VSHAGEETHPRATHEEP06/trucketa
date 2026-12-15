#!/bin/bash
# The load test in AWS. Runs Gatling (load-test/) on the ops instance once per truck count, one step after another,
# through the load balancer to the ingest API. As on the laptop (ADR 0020), each step's trucks start over RAMP
# (default PT1M) and each then drives for HOLD (default PT4M); the steps are 45 s apart.
# Each step's Gatling log, and a line in steps.txt with its trucks, start, end (UTC) and exit code, go to a new
# folder under /opt/results, which is copied to the results bucket at the end.
# Usage, as root: deploy/aws/ops/load-steps.sh 1000 2000 3000 4000 5000
set -euo pipefail
set -a
# Written by the first boot (deploy/aws/stack/ops-user-data.sh.tftpl).
# shellcheck source=/dev/null
source /etc/trucketa.env
set +a
repo=$(cd "$(dirname "$0")/../../.." && pwd)
out=/opt/results/load-$(date -u +%Y%m%dT%H%M%SZ)
mkdir -p "$out"

maven() {
    docker run --rm --network host -v "$repo:/src" -v trucketa-maven:/root/.m2 -w /src eclipse-temurin:25-jdk \
        ./mvnw -B -ntp "$@"
}

echo "Building the load test; the log is $out/build.log"
maven -DskipTests -pl load-test -am install > "$out/build.log" 2>&1

for trucks in "$@"; do
    start=$(date -u +%FT%TZ)
    code=0
    maven -pl load-test gatling:test -Dseed="${SEED:-1}" -Dtrucks="$trucks" -Dramp="${RAMP:-PT1M}" \
        -Dhold="${HOLD:-PT4M}" -DingestUrl="$INGEST_URL" > "$out/gatling-$trucks.log" 2>&1 || code=$?
    echo "$trucks $start $(date -u +%FT%TZ) $code" >> "$out/steps.txt"
    echo "Step of $trucks trucks done at $(date -u +%T), exit $code"
    sleep 45
done

aws s3 cp --recursive --only-show-errors "$out" "s3://$RESULTS_BUCKET/$(basename "$out")/"
echo "Results in $out and in s3://$RESULTS_BUCKET/$(basename "$out")/"
