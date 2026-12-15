#!/bin/bash
# Runs a one-off ECS task, waits for it to stop, and fails unless its container exited with 0. Terraform runs it to
# create the topics (kafka.tf), with these set: AWS_REGION, CLUSTER, TASK_DEFINITION, SUBNETS (comma-separated) and
# SECURITY_GROUP.
set -euo pipefail

task=$(aws ecs run-task --cluster "$CLUSTER" --task-definition "$TASK_DEFINITION" --launch-type FARGATE \
    --network-configuration "awsvpcConfiguration={subnets=[$SUBNETS],securityGroups=[$SECURITY_GROUP],assignPublicIp=ENABLED}" \
    --query 'tasks[0].taskArn' --output text)
if [ -z "$task" ] || [ "$task" = "None" ]; then
    echo "ECS did not start $TASK_DEFINITION" >&2
    exit 1
fi

echo "Started $task; waiting for it to stop"
aws ecs wait tasks-stopped --cluster "$CLUSTER" --tasks "$task"
code=$(aws ecs describe-tasks --cluster "$CLUSTER" --tasks "$task" --query 'tasks[0].containers[0].exitCode' \
    --output text)
if [ "$code" != "0" ]; then
    reason=$(aws ecs describe-tasks --cluster "$CLUSTER" --tasks "$task" --query 'tasks[0].stoppedReason' --output text)
    echo "$task exited with $code ($reason); its log is in CloudWatch, under /trucketa/" >&2
    exit 1
fi
echo "$task succeeded"
