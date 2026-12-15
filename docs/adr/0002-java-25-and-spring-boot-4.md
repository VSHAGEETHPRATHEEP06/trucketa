# 2. Java 25 and Spring Boot 4.2

- Date: 2026-12-11
- Status: Accepted

## Context

The services are long-running JVM processes: an HTTP ingest API that waits on Kafka acknowledgements, and Kafka
Streams applications. Options considered: Java 21 with Spring Boot 3.5, Java 25 with Spring Boot 4.2, Quarkus.

## Decision

Java 25 (the current LTS) and Spring Boot 4.2, built with the Maven wrapper as a multi-module project.

- The ingest API runs request handling on **virtual threads** (`spring.threads.virtual.enabled`). Each request
  blocks until Kafka acknowledges the batch; with virtual threads that costs a small heap object, not a
  platform thread. Since JDK 24 (JEP 491), `synchronized` blocks in the Kafka client no longer pin them.
- Records for DTOs and configuration properties, pattern matching for `instanceof`.
- Spring Boot 4's modular starters (`spring-boot-starter-webmvc`, `-kafka`, `-restclient`) and its matching
  test starters.

## Consequences

- If a library has no Spring Boot 4 release when it is needed, that module may use Boot 3.5, with a new record.
- Many teams still run Java 17 or 21. Nothing here depends on preview features, so moving down to 21 would mean
  replacing virtual-thread pinning assumptions (JEP 491) and little else.
