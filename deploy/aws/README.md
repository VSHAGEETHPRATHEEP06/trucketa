# TruckETA on AWS

Terraform that runs TruckETA in AWS for a demo or a load test, and removes it afterwards
([ADR 0022](../../docs/adr/0022-deploy-to-aws-with-terraform.md)). **It has not been applied yet.** CI checks it
with `terraform validate`, but nothing has run in AWS, so the first apply may still need a fix.

## What it creates

- `base/`, applied once and kept: an AWS Budgets alarm on the whole account, and an image repository per service.
- `stack/`, applied for each demo and destroyed after it: a VPC, MSK with two brokers, ElastiCache for Redis, RDS
  PostgreSQL with PostGIS, the services on ECS Fargate behind a load balancer, Schema Registry, the nightly job's
  schedule, and an ops instance with Prometheus, Tempo, Grafana and the load test.

While the stack runs, it costs about $1.20 an hour at US East list prices, plus data transfer under load. That is an
estimate until a bill shows it. Once destroyed, only the images in ECR are left, at cents a month.

## Before the first apply

- An AWS account in which you may create all of the above, and the AWS CLI v2 signed in to it (`aws configure`, or
  `aws sso login`).
- Terraform 1.6 or later, and Docker.
- This repository pushed to GitHub, with `deploy/`: the ops instance clones it at its first boot.

## Deploy

```bash
# 1. Once, before anything else: the budget alarm, and the image repositories.
terraform -chdir=deploy/aws/base init
terraform -chdir=deploy/aws/base apply -var alert_email=you@example.com

# 2. The images, built for arm64 and tagged with the commit. Again after every change to the services.
deploy/aws/push-images.sh

# 3. Who may open the map, Grafana and the ingest API: your own address.
echo "allowed_cidrs = [\"$(curl -s https://checkip.amazonaws.com)/32\"]" > deploy/aws/stack/terraform.tfvars
# MSK's name for the Kafka version. If 4.1.x.kraft is not listed, add kafka_version = "<a listed one>" to the file.
aws kafka list-kafka-versions --region ap-south-1

# 4. The stack. The apply returns once every service is running and healthy.
terraform -chdir=deploy/aws/stack init
terraform -chdir=deploy/aws/stack apply
```

The apply prints the map's URL, Grafana's, and the ops instance's id. For trucks on the map, add
`-var simulator_trucks=20` to the apply. The nightly job runs at 04:00 Colombo time.

## Load and kill tests

Open a shell on the ops instance: in the EC2 console, select `trucketa-ops`, then Connect and Session Manager; or
run `aws ssm start-session --target <ops_instance_id>` with the Session Manager plugin installed. Then:

```bash
sudo -i
# The load test, one step per truck count (ADR 0020). Each step takes about 6 minutes.
/opt/trucketa/deploy/aws/ops/load-steps.sh 1000 2000 3000 4000 5000

# The kill test, in a second session while a step runs.
/opt/trucketa/deploy/aws/ops/kill-tracking-streams.sh
```

Prometheus is on the ops instance at `localhost:9091`, and Grafana at the URL the apply printed. The results go to
the results bucket.

## Remove it

```bash
# The results bucket goes with the stack: copy it first.
aws s3 sync "s3://$(terraform -chdir=deploy/aws/stack output -raw results_bucket)" ~/trucketa-aws-results/
terraform -chdir=deploy/aws/stack destroy
```

`base` stays, so the budget alarm keeps watching. `terraform -chdir=deploy/aws/base destroy` removes it and the
images.

## When something fails

- A service that keeps failing stops the apply; its log is in CloudWatch, under `/trucketa/<service>`.
- The ops instance's first boot writes its output to `/var/log/cloud-init-output.log`.
- `deploy/aws/check.sh` runs `terraform fmt` and `terraform validate` on both roots, in Docker, with no account.
