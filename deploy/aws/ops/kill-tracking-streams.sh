#!/bin/bash
# The kill test in AWS, as on the laptop (ADR 0020): kills the JVM of one tracking-streams task with SIGKILL, as a
# crash would, through ECS Exec. The other task takes its partitions over once the session timeout (10 s) has passed,
# and ECS starts a replacement. Prometheus on this instance shows how long the trucks' updates were held up; the
# time of the kill goes to kills.txt under /opt/results and to the results bucket.
# Usage, as root, while a load step runs: deploy/aws/ops/kill-tracking-streams.sh
set -euo pipefail
set -a
# Written by the first boot (deploy/aws/stack/ops-user-data.sh.tftpl).
# shellcheck source=/dev/null
source /etc/trucketa.env
set +a
mkdir -p /opt/results

task=$(aws ecs list-tasks --cluster "$CLUSTER" --service-name tracking-streams --desired-status RUNNING \
    --query 'taskArns[0]' --output text)
if [ -z "$task" ] || [ "$task" = "None" ]; then
    echo "No running tracking-streams task" >&2
    exit 1
fi

echo "$(date -u +%FT%TZ) $task" | tee -a /opt/results/kills.txt
# The JVM is the process whose executable is java. ECS's init process runs it, so it is not process 1, which
# would ignore the signal.
aws ecs execute-command --cluster "$CLUSTER" --task "$task" --container tracking-streams --interactive \
    --command "bash -c 'for p in /proc/[0-9]*; do case \$(readlink \$p/exe) in */java) kill -9 \${p#/proc/};; esac; done'"

aws s3 cp --only-show-errors /opt/results/kills.txt "s3://$RESULTS_BUCKET/kills.txt"
