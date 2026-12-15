# 22. Deploy to AWS with Terraform: ECS Fargate, MSK with Standard brokers, ElastiCache and RDS

- Date: 2026-12-14
- Status: Proposed. The Terraform is written, and CI checks it with `terraform validate`; it has not been applied.

## Context

On a laptop, the platform keeps up with 1,000 fixes a second; at 2,000, the laptop itself runs out (ADR 0021).
Reaching the target of 5,000, and running a kill test on real infrastructure, needs a deployment. It should run the
images that run locally, cost little, exist only for a demo or a test of a few hours, and be created and removed
with one command each.

The plan so far named MSK Serverless for Kafka. Its documentation, read for this decision, shows what that would
take:

- IAM access control is required on every Serverless cluster. Every service, Schema Registry and the topic script
  would need AWS's IAM login library and SASL settings, and Schema Registry an image of its own that includes the
  library.
- Kafka Streams cannot create its internal topics there: it sets `segment.bytes`, which Serverless does not allow.
  Every changelog and repartition topic would have to be created beforehand, under the name its topology
  generates, and kept in step with every change to a topology.
- The documentation does not say whether transactions, and so `exactly_once_v2` (ADR 0007), work there.

## Decision

Terraform in `deploy/aws`, in two roots. `deploy/aws/README.md` gives the steps.

- **`base`, applied first and kept between demos:** an AWS Budgets alarm on the whole account, at 50% and 100% of
  a monthly amount (20 USD unless set) and when the month's forecast passes it; and an ECR repository per service
  image, which keeps the five newest.
- **`stack`, applied for a demo and destroyed after it:**
  - **Kafka on Amazon MSK with Standard brokers:** two `kafka.m7g.large` brokers in two availability zones, TLS
    between clients and brokers, and no client authentication. Kafka Streams creates its internal topics, and
    exactly-once works, as on any Kafka cluster. The services' Kafka settings change only in their bootstrap
    servers and `SPRING_KAFKA_SECURITY_PROTOCOL=SSL`.
  - **Topics:** `deploy/create-topics.sh`, which kafka-init now runs locally too, with two replicas instead of one.
    Terraform runs it as a one-off ECS task and waits for it to succeed before it starts the services (ADR 0008).
  - **Services:** ECS Fargate on arm64 (Graviton), the architecture of images built on an Apple Silicon laptop.
    The same images, from ECR. Two tasks each of ingest-api, tracking-streams and the notifier, where each Streams
    app keeps one standby copy of its state stores (`STANDBY_REPLICAS=1`), and one each of tracking-api and
    history; counts and sizes are variables. Each task registers in Cloud Map as `<service>.trucketa.internal`. A
    container health check on `/actuator/health`, as in Compose, lets ECS replace a task whose Streams client has
    shut down (ADR 0012). The nightly job runs on an EventBridge Scheduler schedule at 04:00 Colombo time; the
    simulator runs only when asked for.
  - **Schema Registry:** the same `cp-schema-registry` image, on Fargate.
  - **Redis:** ElastiCache for Redis OSS 7.1, one node, with cluster mode disabled, which ADR 0021's script needs;
    TLS in transit.
  - **PostgreSQL:** RDS PostgreSQL 17, with the PostGIS extension that the history's first migration creates. RDS
    keeps the password in Secrets Manager and ECS hands it to the tasks, so it is in neither the code nor
    Terraform's state.
  - **Network:** one VPC over two availability zones, without a NAT gateway. The tasks are in public subnets with
    public addresses, to reach ECR, Docker Hub and CloudWatch; Kafka, Redis and PostgreSQL are in private subnets
    with no route out. Security groups admit only the traffic named in `network.tf`.
  - **Load balancer:** one, open only to the addresses in `allowed_cidrs`: the map on port 80, Grafana on 3000 and
    the ingest API on 8085. Plain HTTP: a demo has no domain to hold a certificate for.
  - **An ops instance:** one EC2 instance, reached through Session Manager, with no SSH port open. It runs
    Prometheus, Tempo and Grafana as Compose does (ADR 0019), except that Prometheus finds the tasks through Cloud
    Map, so a second task or a replacement is scraped without a change. It also runs the Gatling load test
    (ADR 0020) from inside the region, through the load balancer, and the kill test: a SIGKILL to one
    tracking-streams JVM through ECS Exec, as a crash would send. The tasks run under ECS's init process, so the
    JVM is not process 1, which would ignore that signal.

## Alternatives considered

- **MSK Serverless,** the earlier plan, for the reasons above. It would not cost less either: in the US East
  examples on AWS's pricing page, a Serverless cluster is $0.75 an hour before its partition and data charges, and
  a `kafka.m7g.large` broker $0.204, so two of them $0.41.
- **MSK Express brokers:** Kafka Streams can now create its topics there too, but Express clusters span three
  availability zones, and each broker costs more than a Standard one.
- **Kafka on one EC2 instance,** which the earlier plan named for a short demo: the cheapest, but a single broker
  that this project would have to run itself.
- **IAM or SCRAM authentication on MSK, with an ACL per service (ADR 0008):** the next step for anything left
  running. For a demo of a few hours, the security groups are the boundary.
- **Private subnets for the tasks, behind a NAT gateway:** the usual layout, but billed by the hour and by the
  gigabyte, and it adds nothing a demo needs.
- **ElastiCache Serverless:** it behaves as a cluster in cluster mode, and the progress script uses the keys of
  many routes in one call (ADR 0021).

## Consequences

- Nothing runs in AWS yet. `terraform validate` checks the configuration against the provider's schemas, not
  against an account: the first apply may still find a version name, a quota or a setting to fix. Of everything in
  the stack, MSK takes the longest to create and to delete.
- The cost is an estimate until a bill shows it: about $1.20 an hour while the stack runs, at US East list prices
  (the brokers and the Fargate tasks about a third each), before data transfer between zones, which grows with
  the load. Destroyed, only the images in ECR are left, at cents a month.
- The ACLs that ADR 0008 calls for are not enforced: without client authentication, there are no per-service
  rights, and any task in the services' security group could create a topic. The brokers still create no topic on
  first use (`auto.create.topics.enable=false`).
- The services register their schemas on first use, as locally. The deployment step that ADR 0006 plans, to
  register them instead, is not built.
- The tracking topics keep 6 partitions, so up to 6 tracking-streams tasks can share the work.
- The ops instance clones the repository from GitHub at its first boot, so `deploy/` has to be pushed before an
  apply.
