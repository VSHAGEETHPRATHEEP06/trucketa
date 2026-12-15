# 1. Record architecture decisions

- Date: 2026-12-11
- Status: Accepted

## Context

TruckETA is built in the open. Readers, and the author six months from now, need to know why the system looks
the way it does, not only what it does.

## Decision

Every decision that had a real alternative gets a short record in `docs/adr/`, in the format Michael Nygard
described: context, decision, consequences. Records are numbered and never rewritten. A changed decision gets a
new record that supersedes the old one.

Statuses: **Proposed** (designed, not built yet), **Accepted** (built), **Superseded by N**.

## Consequences

Writing a record takes ten minutes and forces the alternative to be named. Records for parts that are not built
yet stay Proposed until the code exists, so the list doubles as an honest status page.
