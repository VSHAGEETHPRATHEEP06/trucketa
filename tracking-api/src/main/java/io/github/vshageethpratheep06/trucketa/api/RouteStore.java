package io.github.vshageethpratheep06.trucketa.api;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.CustomerNotification;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Plan;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.PlannedStop;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Progress;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Route;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.StopChange;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.StopStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * The latest state of every route, in Redis. Everything here can be rebuilt by replaying the route-plans,
 * route-progress, stop-events and notifications topics, so Redis is a cache, not a source of truth (ADR 0011).
 *
 * <p>Keys: {@code trucketa:plan:<routeId>} and {@code trucketa:progress:<routeId>} hold JSON,
 * {@code trucketa:progress-time:<routeId>} the stored progress's device time in epoch milliseconds, the hash
 * {@code trucketa:stops:<routeId>} one JSON stop status per stop id, and the hash
 * {@code trucketa:notifications:<routeId>} one JSON message per notification id, all with a TTL;
 * {@code trucketa:routes} is a sorted set of route ids by last update. Every accepted change is also published on
 * {@code trucketa:live:<event>:<routeId>}, where the event is {@value #PROGRESS_EVENT}, {@value #STOP_EVENT} or
 * {@value #NOTIFICATION_EVENT}, for the SSE streams of every API instance.
 *
 * <p>The progress script uses keys of many routes in one call, so Redis must not run in cluster mode.
 */
@Component
public class RouteStore {

    public static final String LIVE_CHANNEL_PREFIX = "trucketa:live:";
    /** The SSE event, and channel segment, of a progress update. */
    public static final String PROGRESS_EVENT = "progress";
    /** The SSE event, and channel segment, of a stop status. */
    public static final String STOP_EVENT = "stop";
    /** The SSE event, and channel segment, of a message to a customer. */
    public static final String NOTIFICATION_EVENT = "notification";
    static final String ROUTES = "trucketa:routes";
    static final int MAX_ROUTES = 1_000;
    /** Returns 1 for each update stored and published, 0 for each one that was not newer. */
    private static final RedisScript<List> SAVE_PROGRESS =
            RedisScript.of(new ClassPathResource("redis/save-progress.lua"), List.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration retention;
    private final Clock clock;

    public RouteStore(StringRedisTemplate redis, JsonMapper json, TrackingApiProperties properties, Clock clock) {
        this.redis = redis;
        this.json = json;
        this.retention = properties.retention();
        this.clock = clock;
    }

    public void savePlan(Plan plan) {
        redis.opsForValue().set(planKey(plan.routeId()), json.writeValueAsString(plan), retention);
        touch(plan.routeId());
    }

    /**
     * Stores and publishes each update unless Redis already holds the same or newer progress for its route, by
     * device time. The updates are taken in order, so of two updates for one route, the second counts only if it
     * is newer than the first. Replaying the topic after a restart therefore never sends old positions to the map.
     *
     * <p>The whole batch is one Redis call: a script that compares and writes each update in one step, so no other
     * writer can come between the two (ADR 0021).
     *
     * @return for each update, whether it was newer and has been published
     */
    public List<Boolean> saveProgress(List<Progress> updates) {
        if (updates.isEmpty()) {
            return List.of();
        }
        List<String> keys = new ArrayList<>(1 + 2 * updates.size());
        List<String> args = new ArrayList<>(2 + 4 * updates.size());
        keys.add(ROUTES);
        args.add(Long.toString(retention.toMillis()));
        args.add(Long.toString(clock.millis()));
        for (Progress progress : updates) {
            keys.add(progressKey(progress.routeId()));
            keys.add(progressTimeKey(progress.routeId()));
            args.add(progress.routeId());
            args.add(Long.toString(progress.deviceTime().toEpochMilli()));
            args.add(json.writeValueAsString(progress));
            args.add(liveChannel(PROGRESS_EVENT, progress.routeId()));
        }
        List<?> replies = Objects.requireNonNull(redis.execute(SAVE_PROGRESS, keys, args.toArray()));
        return replies.stream().map(reply -> reply instanceof Long published && published == 1).toList();
    }

    /** {@link #saveProgress(List)} for one update. */
    public boolean saveProgress(Progress progress) {
        return saveProgress(List.of(progress)).getFirst();
    }

    /**
     * Applies a stop change to the stop's status, then stores and publishes the status, unless Redis already
     * holds this change or a later one for the stop: a replayed change neither moves a stop back nor reaches the
     * map again.
     *
     * @return whether the change was applied and published
     */
    public boolean saveStopChange(StopChange change) {
        String key = stopsKey(change.routeId());
        Object stored = redis.opsForHash().get(key, change.stopId());
        StopStatus previous = stored == null ? null : json.readValue((String) stored, StopStatus.class);
        if (previous != null && (previous.eventId().equals(change.eventId())
                || change.confirmedTime().isBefore(previous.updatedAt()))) {
            return false;
        }
        String body = json.writeValueAsString(StopStatus.after(previous, change));
        redis.opsForHash().put(key, change.stopId(), body);
        redis.expire(key, retention);
        touch(change.routeId());
        redis.convertAndSend(liveChannel(STOP_EVENT, change.routeId()), body);
        return true;
    }

    /**
     * Stores and publishes a message to a customer unless Redis already holds a message with its id. The notifier
     * gives a message the same id however often it is derived, so a copy, from a replay or a redelivery, is stored
     * and pushed to the map once (ADR 0018).
     *
     * @return whether the message was new and has been published
     */
    public boolean saveNotification(CustomerNotification notification) {
        String key = notificationsKey(notification.routeId());
        String body = json.writeValueAsString(notification);
        if (!Boolean.TRUE.equals(redis.opsForHash().putIfAbsent(key, notification.notificationId(), body))) {
            return false;
        }
        redis.expire(key, retention);
        touch(notification.routeId());
        redis.convertAndSend(liveChannel(NOTIFICATION_EVENT, notification.routeId()), body);
        return true;
    }

    public Optional<Route> route(String routeId) {
        Optional<Plan> plan = read(planKey(routeId), Plan.class);
        Optional<Progress> progress = progress(routeId);
        if (plan.isEmpty() && progress.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Route(plan.orElse(null), progress.orElse(null), stops(routeId, plan.orElse(null)),
                notifications(routeId)));
    }

    public Optional<Progress> progress(String routeId) {
        return read(progressKey(routeId), Progress.class);
    }

    /**
     * The status of each stop that has had a change, in plan order. With a plan, only its stops: a stop dropped
     * from a newer plan version is no longer shown.
     */
    public List<StopStatus> stops(String routeId, Plan plan) {
        Set<String> planned = plan == null ? null
                : plan.stops().stream().map(PlannedStop::stopId).collect(Collectors.toSet());
        return redis.opsForHash().values(stopsKey(routeId)).stream()
                .map(body -> json.readValue((String) body, StopStatus.class))
                .filter(status -> planned == null || planned.contains(status.stopId()))
                .sorted(Comparator.comparingInt(StopStatus::sequence))
                .toList();
    }

    /**
     * What the customers of a route's stops have been told, oldest first; empty for a route without messages,
     * known or not.
     */
    public List<CustomerNotification> notifications(String routeId) {
        return redis.opsForHash().values(notificationsKey(routeId)).stream()
                .map(body -> json.readValue((String) body, CustomerNotification.class))
                .sorted(Comparator.comparing(CustomerNotification::deviceTime)
                        .thenComparing(CustomerNotification::stopId)
                        .thenComparingInt(CustomerNotification::sequence))
                .toList();
    }

    /** Routes updated within the retention period, most recently updated first. */
    public List<Route> activeRoutes() {
        redis.opsForZSet().removeRangeByScore(ROUTES, 0, clock.millis() - retention.toMillis());
        Set<String> ids = redis.opsForZSet().reverseRange(ROUTES, 0, MAX_ROUTES - 1);
        List<Route> routes = new ArrayList<>();
        if (ids != null) {
            ids.forEach(id -> route(id).ifPresent(routes::add));
        }
        return routes;
    }

    private void touch(String routeId) {
        redis.opsForZSet().add(ROUTES, routeId, clock.millis());
    }

    private <T> Optional<T> read(String key, Class<T> type) {
        String body = redis.opsForValue().get(key);
        return body == null ? Optional.empty() : Optional.of(json.readValue(body, type));
    }

    public static String liveChannel(String event, String routeId) {
        return LIVE_CHANNEL_PREFIX + event + ":" + routeId;
    }

    static String planKey(String routeId) {
        return "trucketa:plan:" + routeId;
    }

    static String progressKey(String routeId) {
        return "trucketa:progress:" + routeId;
    }

    static String progressTimeKey(String routeId) {
        return "trucketa:progress-time:" + routeId;
    }

    static String stopsKey(String routeId) {
        return "trucketa:stops:" + routeId;
    }

    static String notificationsKey(String routeId) {
        return "trucketa:notifications:" + routeId;
    }
}
