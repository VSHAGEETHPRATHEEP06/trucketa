#!/bin/bash
# Starts Prometheus, Tempo and Grafana on the ops instance, set up as in docker-compose.yml (ADR 0019), except that
# Prometheus finds the tasks through Cloud Map DNS (prometheus.yml, next to this script). The services send their
# traces to port 4318 here; the load balancer forwards its port 3000 to Grafana. The first boot runs it.
set -euo pipefail
repo=$(cd "$(dirname "$0")/../../.." && pwd)

docker network create trucketa > /dev/null 2>&1 || true

# Published on this instance only, on the port step numbers have been read from locally.
docker run -d --name prometheus --network trucketa --restart unless-stopped -p 127.0.0.1:9091:9090 \
    -v "$repo/deploy/aws/ops/prometheus.yml:/etc/prometheus/prometheus.yml:ro" \
    prom/prometheus:v3.15.0 \
    --config.file=/etc/prometheus/prometheus.yml --storage.tsdb.path=/prometheus --storage.tsdb.retention.time=7d \
    --web.enable-remote-write-receiver

# Go does not see the container's memory limit without GOMEMLIMIT (see docker-compose.yml).
docker run -d --name tempo --network trucketa --restart unless-stopped -p 4318:4318 --memory 2g \
    -e GOMEMLIMIT=1600MiB -v "$repo/observability/tempo.yaml:/etc/tempo.yaml:ro" \
    grafana/tempo:3.1.2 -config.file=/etc/tempo.yaml

# Anyone the load balancer lets in may look, and no one can log in to change anything.
docker run -d --name grafana --network trucketa --restart unless-stopped -p 3000:3000 \
    -e GF_AUTH_ANONYMOUS_ENABLED=true -e GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer -e GF_AUTH_DISABLE_LOGIN_FORM=true \
    -e GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH=/var/lib/grafana/dashboards/trucketa.json \
    -e GF_ANALYTICS_REPORTING_ENABLED=false -e GF_ANALYTICS_CHECK_FOR_UPDATES=false \
    -e GF_PLUGINS_PREINSTALL_DISABLED=true \
    -v "$repo/observability/grafana/provisioning/datasources:/etc/grafana/provisioning/datasources:ro" \
    -v "$repo/observability/grafana/provisioning/dashboards:/etc/grafana/provisioning/dashboards:ro" \
    -v "$repo/observability/grafana/dashboards:/var/lib/grafana/dashboards:ro" \
    grafana/grafana:12.4.12
