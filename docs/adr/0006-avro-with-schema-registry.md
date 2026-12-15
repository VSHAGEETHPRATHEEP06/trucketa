# 6. Avro with Schema Registry, BACKWARD compatibility

- Date: 2026-12-11
- Status: Accepted

## Context

Several services produce and consume the same topics and will be deployed at different times. A field renamed
in one service must not break the others. Options: JSON without schemas, JSON Schema, Protobuf, Avro.

## Decision

- Avro schemas live in the `contracts` module (`src/main/avro`), and Java classes are generated from them at
  build time. Every service depends on `contracts`.
- Confluent Schema Registry stores the schemas, with **BACKWARD** compatibility as the default: a consumer on
  the new schema can read data written with the old one. New fields need defaults.
- Serializers register a schema when they first write a record with it, and Schema Registry rejects one that
  breaks compatibility; the tests use an in-memory registry. Planned, not built: a deployment step that registers
  the schemas, with `auto.register.schemas` turned off in deployed services, so that no service adds a schema
  version by itself. The first AWS deployment registers them as locally (ADR 0022).
- Avro 1.12 only loads generated classes from trusted packages (CVE-2024-47561). `TrustedContracts.install()`
  trusts exactly the `contracts` package and nothing else.

## Consequences

- Records are compact and typed, and schema changes are checked before they reach consumers.
- Reading a topic by hand needs an Avro-aware tool (`kafka-avro-console-consumer`, Kafka UI).
- Protobuf would also work. Avro was chosen because it is the default in the Kafka and Confluent ecosystem
  and its schema-evolution rules are the ones most teams already know.
