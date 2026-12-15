# 11. Redis and Server-Sent Events for the live map

- Date: 2026-12-11
- Status: Accepted

## Context

Customers watch one delivery; dispatchers watch many routes. Updates flow one way, from server to browser. The
page must load the current state instantly and then receive changes within two seconds. Options: polling a REST
API, WebSockets, Server-Sent Events (SSE).

## Decision

- A **tracking API** consumes `route-plans` and `route-progress` (read committed) and keeps the latest plan and
  progress of each route in **Redis** as JSON, with a 36-hour TTL, plus a sorted set of active routes.
- An update no newer, by device time, than the stored one is dropped. Replaying the topics therefore never sends
  an old position to the map.
- `GET /v1/routes` and `GET /v1/routes/{routeId}` return the current state from Redis.
- `GET /v1/routes/{routeId}/stream` is an **SSE** stream: the current state first, then every change.
  `GET /v1/stream` streams every route, for the dispatcher map.
- With several API instances, each accepted update is published on Redis pub/sub
  (`trucketa:live:<event>:<routeId>`, where the event is the SSE event name: `progress`, and since ADR 0009 also
  `stop`), and every instance pushes it to its own SSE clients, so any instance can serve any browser.

## Consequences

- SSE is plain HTTP: it passes through proxies and load balancers, and browsers reconnect automatically.
  WebSockets would add a bidirectional channel nobody needs here.
- Events carry no ids, so nothing is replayed after a reconnect. Instead, the per-route stream starts with the
  current state, and the map reloads `GET /v1/routes` whenever its stream reconnects.
- Redis holds only rebuildable state. If it is flushed, replaying the topics rebuilds it: the compacted ones
  hold every route's latest state, and `stop-events` keeps 7 days, longer than the 36-hour TTL.
- Open SSE connections would hold up a graceful shutdown for their whole timeout, so the API closes them as
  soon as shutdown starts; browsers reconnect to an instance that is still running.
- Interactive queries on the Streams state stores could serve reads without Redis, but would tie the read path
  to rebalances of the Streams app. Keeping reads separate is simpler to scale and to explain.
