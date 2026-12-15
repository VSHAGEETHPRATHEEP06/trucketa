# 8. Topics are created outside the applications

- Date: 2026-12-11
- Status: Accepted

## Context

Spring Kafka can create topics at startup from `NewTopic` beans. That gives every service admin rights on the
cluster and spreads partition counts and retention across services, where two services can disagree.

## Decision

- Topics are infrastructure. Locally, the `kafka-init` service in `docker-compose.yml` creates them; in AWS,
  Terraform will. Partition counts, retention and compaction are defined in one place.
- The broker runs with `auto.create.topics.enable=false`, so a typo in a topic name fails instead of creating
  a new topic.
- Kafka Streams still creates its own internal changelog and repartition topics, which is how it is designed
  to work. In AWS that needs create rights on topics with the application-id prefix only.

## Consequences

- Applications need only read and write permissions on their topics.
- Starting a service before the topics exist fails fast. `docker compose up` runs `kafka-init` once Kafka is
  healthy, so the local order works.
