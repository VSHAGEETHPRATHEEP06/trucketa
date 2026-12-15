package io.github.vshageethpratheep06.trucketa.loadtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice.Fix;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;

class LoadTruckTest {

    private static final Instant START = Instant.parse("2026-12-14T03:00:00Z");
    private static final Pattern LAT = Pattern.compile("\"lat\":([-0-9.E]+)");

    /** GPS noise and nothing else: no signal loss, hold-ups or traffic. */
    private static Fleet clean(double resendProbability, Duration uploadEvery) {
        return new Fleet(START, 7, uploadEvery, resendProbability, Conditions.clean(8), Traffic.none(), Fleet.DEPOT,
                6, 8_000, Duration.ofMinutes(2), 40 / 3.6);
    }

    @Test
    void theFirstUploadIsTheRoutePlanThenEachHoldsAFixForEverySecond() {
        LoadTruck truck = clean(0, Duration.ofSeconds(5)).truck(1, START);

        LoadTruck.Upload first = truck.upload(START);
        assertThat(first.planJson()).contains("\"routeId\":\"" + truck.routeId() + "\"");
        assertThat(first.fixes()).isEmpty();
        assertThat(first.pingsJson()).isNull();

        LoadTruck.Upload second = truck.upload(START.plusSeconds(5));
        assertThat(second.planJson()).isNull();
        assertThat(second.fixes()).extracting(Fix::deviceTime)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 5).mapToObj(START::plusSeconds).toList());
        assertThat(second.fixes()).allSatisfy(fix -> {
            assertThat(fix.routeId()).isEqualTo(truck.routeId());
            assertThat(fix.truckId()).isEqualTo("L-00001");
        });
    }

    @Test
    void anUploadThatIsNotAcknowledgedIsSentAgainWithTheNextOne() {
        LoadTruck truck = clean(1.0, Duration.ofSeconds(5)).truck(1, START);
        truck.upload(START);

        List<Fix> first = truck.upload(START.plusSeconds(5)).fixes();
        List<Fix> second = truck.upload(START.plusSeconds(10)).fixes();

        assertThat(first).hasSize(5);
        assertThat(second).hasSize(10).containsAll(first);
    }

    @Test
    void anUploadThatDidNotGetThroughGoesAgainWithTheNextOnePlanFirst() {
        LoadTruck truck = clean(0, Duration.ofSeconds(5)).truck(1, START);

        LoadTruck.Upload lostPlan = truck.upload(START);
        truck.notSent(lostPlan);
        LoadTruck.Upload second = truck.upload(START.plusSeconds(5));
        assertThat(second.planJson()).isEqualTo(lostPlan.planJson());
        assertThat(second.fixes()).hasSize(5);

        truck.notSent(second);
        LoadTruck.Upload third = truck.upload(START.plusSeconds(10));
        assertThat(third.planJson()).isEqualTo(lostPlan.planJson());
        assertThat(third.fixes()).hasSize(10).containsAll(second.fixes());

        LoadTruck.Upload fourth = truck.upload(START.plusSeconds(15));
        assertThat(fourth.planJson()).isNull();
        assertThat(fourth.fixes()).hasSize(5).doesNotContainAnyElementsOf(third.fixes());
    }

    @Test
    void backAtTheDepotTheTruckStartsANewRouteAndSendsItsPlanBeforeItsFixes() {
        LoadTruck truck = clean(0, Duration.ofMinutes(1)).truck(3, START);
        String firstRoute = truck.routeId();
        truck.upload(START);

        Instant now = START;
        LoadTruck.Upload upload = null;
        while (upload == null || upload.planJson() == null) {
            // Until the new plan, every fix is the first route's.
            if (upload != null) {
                assertThat(upload.fixes()).extracting(Fix::routeId).containsOnly(firstRoute);
            }
            now = now.plus(Duration.ofMinutes(1));
            assertThat(now).isBefore(START.plus(Duration.ofHours(8)));
            upload = truck.upload(now);
        }

        assertThat(truck.routeId()).isEqualTo("R-20261214-030000-L00003-2");
        assertThat(upload.planJson()).contains("\"routeId\":\"R-20261214-030000-L00003-2\"");
        assertThat(upload.fixes()).extracting(Fix::routeId).isSubsetOf(firstRoute, truck.routeId());
    }

    @Test
    void idsNameTheRunTheTruckAndTheTrip() {
        LoadTruck truck = clean(0, Duration.ofSeconds(5)).truck(42, START);

        assertThat(truck.truckId()).isEqualTo("L-00042");
        assertThat(truck.routeId()).isEqualTo("R-20261214-030000-L00042-1");
    }

    @Test
    void theSameSeedGivesATruckTheSameRouteAndEachTruckItsOwn() {
        Fleet fleet = clean(0, Duration.ofSeconds(5));

        List<String> one = stopLatitudes(fleet.truck(1, START).upload(START).planJson());
        List<String> again = stopLatitudes(clean(0, Duration.ofSeconds(5)).truck(1, START).upload(START).planJson());
        List<String> other = stopLatitudes(fleet.truck(2, START).upload(START).planJson());

        assertThat(one).hasSize(6).isEqualTo(again).isNotEqualTo(other);
    }

    /** The stops' latitudes, without the depot's. */
    private static List<String> stopLatitudes(String planJson) {
        Matcher lat = LAT.matcher(planJson.substring(planJson.indexOf("\"stops\"")));
        return lat.results().map(match -> match.group(1)).toList();
    }
}
