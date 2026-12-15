#!/bin/bash
# Checks the AWS deployment's Terraform without an AWS account: the formatting, then `terraform validate` on both
# roots. Terraform runs in Docker, so nothing needs installing. CI runs it too.
set -euo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)

# The roots' providers are downloaded once, into a cache under deploy/aws/.terraform (ignored by git).
mkdir -p "$repo/deploy/aws/.terraform/plugin-cache"

terraform() {
    docker run --rm -v "$repo:/repo" -w /repo/deploy/aws -e TF_IN_AUTOMATION=1 \
        -e TF_PLUGIN_CACHE_DIR=/repo/deploy/aws/.terraform/plugin-cache hashicorp/terraform:1.17.3 "$@"
}

terraform fmt -check -recursive -diff
for root in base stack; do
    terraform -chdir="$root" init -backend=false -input=false -no-color > /dev/null
    terraform -chdir="$root" validate -no-color
done
