package io.github.vshageethpratheep06.trucketa.loadtest;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.pace;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

/**
 * Trucks uploading to the ingest API, started over {@code ramp} and each then driving for {@code hold}. Each virtual
 * user is one truck ({@link LoadTruck}): it sends its route plan, then every {@code uploadEvery} the fixes its device
 * recorded, one a second. So {@code trucks} trucks send about {@code trucks} fixes a second, in
 * {@code trucks / uploadEvery} requests a second.
 *
 * <pre>
 * ./mvnw -pl load-test gatling:test -Dtrucks=1000 -DuploadEvery=PT5S -Dramp=PT2M -Dhold=PT10M
 * </pre>
 *
 * Gatling reports the ingest API's side. The platform's side, the time from a fix to the live map and the
 * consumer lag, is on the Grafana dashboard (ADR 0019).
 */
public class FleetSimulation extends Simulation {

    private static final int TRUCKS = Integer.getInteger("trucks", 100);
    private static final Duration UPLOAD_EVERY = Duration.parse(System.getProperty("uploadEvery", "PT5S"));
    private static final Duration RAMP = Duration.parse(System.getProperty("ramp", "PT1M"));
    private static final Duration HOLD = Duration.parse(System.getProperty("hold", "PT5M"));
    private static final String INGEST_URL = System.getProperty("ingestUrl", "http://localhost:8085");
    private static final long SEED = Long.getLong("seed", ThreadLocalRandom.current().nextLong());

    private final Fleet fleet = Fleet.standard(Instant.now(), SEED, UPLOAD_EVERY);
    private final AtomicInteger trucksStarted = new AtomicInteger();

    private final HttpProtocolBuilder ingest = http.baseUrl(INGEST_URL)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            // One pool for all the trucks: a connection each would run a laptop out of file descriptors.
            .shareConnections();

    private final ScenarioBuilder trucks = scenario("Trucks")
            .exec(session -> session.set("truck", fleet.truck(trucksStarted.incrementAndGet(), Instant.now())))
            .during(HOLD).on(
                    pace(UPLOAD_EVERY),
                    exec(session -> {
                        LoadTruck.Upload upload = session.<LoadTruck>get("truck").upload(Instant.now());
                        return session
                                .set("upload", upload)
                                .set("plan", upload.planJson() == null ? "" : upload.planJson())
                                .set("pings", upload.fixes().isEmpty() ? "" : upload.pingsJson())
                                .set("fixCount", upload.fixes().size());
                    }),
                    // A new route's plan goes before its first fix.
                    doIf(session -> !session.getString("plan").isEmpty()).then(
                            exec(http("route plan").post("/v1/route-plans").body(StringBody("#{plan}"))
                                    .check(status().is(202)))
                                    .exec(FleetSimulation::keepIfNotSent)),
                    doIf(session -> session.getInt("fixCount") > 0).then(
                            exec(http("fixes").post("/v1/pings").body(StringBody("#{pings}"))
                                    .check(status().is(202),
                                            jsonPath("$.accepted").ofInt()
                                                    .is(session -> session.getInt("fixCount"))))
                                    .exec(FleetSimulation::keepIfNotSent)));

    {
        setUp(trucks.injectOpen(rampUsers(TRUCKS).during(RAMP)))
                .protocols(ingest)
                .assertions(global().failedRequests().percent().lt(1.0));
    }

    /**
     * After a request that failed (Gatling still counts it), the truck keeps the upload for its next one, and
     * fixes wait for a plan that did not get through.
     */
    private static Session keepIfNotSent(Session session) {
        if (!session.isFailed()) {
            return session;
        }
        session.<LoadTruck>get("truck").notSent(session.get("upload"));
        return session.markAsSucceeded().set("fixCount", 0);
    }

    @Override
    public void before() {
        System.out.printf("%d trucks uploading every %s to %s: ramp %s, hold %s, seed %d, starting %s%n",
                TRUCKS, UPLOAD_EVERY, INGEST_URL, RAMP, HOLD, SEED, Instant.now());
    }
}
