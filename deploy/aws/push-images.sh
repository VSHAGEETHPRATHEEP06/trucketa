#!/bin/bash
# Builds each service's image for arm64, the platform the Fargate tasks run on, and pushes it to ECR, tagged with the
# commit. Needs Docker, the AWS CLI, Terraform, and deploy/aws/base applied. Writes the tag to
# deploy/aws/stack/image.auto.tfvars, where the stack's next plan or apply reads it.
set -euo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
cd "$repo"

region=$(terraform -chdir=deploy/aws/base output -raw region)
registry=$(terraform -chdir=deploy/aws/base output -raw registry)
tag=$(git rev-parse --short=12 HEAD)
# Images built from changes not yet committed say so in their tag.
if [ -n "$(git status --porcelain)" ]; then
    tag="$tag-dirty"
fi

# The jars, and the OpenTelemetry agent the images include (see Dockerfile).
./mvnw -B -ntp -DskipTests package

aws ecr get-login-password --region "$region" | docker login --username AWS --password-stdin "$registry"
for module in ingest-api tracking-streams notifier tracking-api history travel-times fleet-simulator; do
    image="$registry/trucketa/$module:$tag"
    docker build --platform linux/arm64 --build-arg MODULE="$module" -t "$image" .
    docker push "$image"
done

echo "image_tag = \"$tag\"" > deploy/aws/stack/image.auto.tfvars
echo "Pushed the images tagged $tag"
