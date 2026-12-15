package io.github.vshageethpratheep06.trucketa.simulator.domain;

import java.time.Duration;

/**
 * What makes tracking hard, as simulated: GPS error, traffic, drivers who do not follow the plan exactly, and
 * devices that lose signal or send an upload twice. Arrival detection is tuned and scored on {@link #realistic()}.
 * Every number in it is an assumption, stated so that a result can be reproduced and questioned.
 *
 * @param gpsNoiseM                   standard deviation of GPS error, per axis
 * @param jumpProbability             chance that a fix is a multipath jump (tall buildings) instead of plain noise
 * @param jumpMinM                    shortest such jump
 * @param jumpMaxM                    longest such jump
 * @param stoppedSpeedNoiseMps        speed a device reports while standing still (Doppler jitter)
 * @param parkingOffsetMaxM           how far from the stop's geocode the truck may park
 * @param dwellMinFactor              shortest real time at a stop, as a multiple of the planned dwell
 * @param dwellMaxFactor              longest real time at a stop, as a multiple of the planned dwell
 * @param redLightsPerKm              red lights met per kilometre driven
 * @param redLightMax                 longest wait at a red light; the shortest is 5 s
 * @param approachRedLightProbability chance of a red light 20 to 70 m before a stop
 * @param passByProbability           chance that a stop lies beside the leg to the stop before it, so the truck
 *                                    drives past it before delivering there
 * @param passByMinM                  closest such a stop is to that leg
 * @param passByMaxM                  farthest such a stop is from that leg
 * @param passByRedLightProbability   chance that the truck waits at a red light right beside such a stop
 * @param passByRedLightMax           longest such wait; the shortest is 10 s
 * @param swapProbability             chance per route that the driver visits two neighbouring stops in the other
 *                                    order
 * @param signalLossProbability       chance per fix that the device loses signal on the road
 * @param signalLossDuration          how long it then stays offline
 * @param signalLossAtStopProbability chance per stop that the device loses signal while parked (a loading bay, an
 *                                    underground car park), until shortly after the truck leaves
 * @param resendProbability           chance per upload that the device misses the acknowledgement, so it sends the
 *                                    same fixes again with its next upload
 */
public record Conditions(
        double gpsNoiseM,
        double jumpProbability,
        double jumpMinM,
        double jumpMaxM,
        double stoppedSpeedNoiseMps,
        double parkingOffsetMaxM,
        double dwellMinFactor,
        double dwellMaxFactor,
        double redLightsPerKm,
        Duration redLightMax,
        double approachRedLightProbability,
        double passByProbability,
        double passByMinM,
        double passByMaxM,
        double passByRedLightProbability,
        Duration passByRedLightMax,
        double swapProbability,
        double signalLossProbability,
        Duration signalLossDuration,
        double signalLossAtStopProbability,
        double resendProbability) {

    /**
     * The conditions arrival detection is tuned and scored on, there without the resends: tracking-streams drops
     * those before arrival detection.
     */
    public static Conditions realistic() {
        return new Conditions(
                8, 0.01, 40, 120, 0.3,
                35, 0.75, 1.5,
                0.8, Duration.ofSeconds(60), 0.2,
                0.25, 10, 50, 0.5, Duration.ofSeconds(90),
                0.1,
                0.002, Duration.ofSeconds(30), 0.1,
                0.01);
    }

    /**
     * Plain GPS noise and nothing else: trucks follow the plan, park on the geocode, meet no traffic, and devices
     * never lose signal or resend.
     */
    public static Conditions clean(double gpsNoiseM) {
        return new Conditions(
                gpsNoiseM, 0, 0, 0, 0,
                0, 1, 1,
                0, Duration.ZERO, 0,
                0, 0, 0, 0, Duration.ZERO,
                0,
                0, Duration.ZERO, 0,
                0);
    }

    public Conditions withGpsNoise(double metres) {
        return new Conditions(metres, jumpProbability, jumpMinM, jumpMaxM, stoppedSpeedNoiseMps,
                parkingOffsetMaxM, dwellMinFactor, dwellMaxFactor, redLightsPerKm, redLightMax,
                approachRedLightProbability, passByProbability, passByMinM, passByMaxM, passByRedLightProbability,
                passByRedLightMax, swapProbability, signalLossProbability, signalLossDuration,
                signalLossAtStopProbability, resendProbability);
    }

    public Conditions withSignalLoss(double probability, Duration duration) {
        return new Conditions(gpsNoiseM, jumpProbability, jumpMinM, jumpMaxM, stoppedSpeedNoiseMps,
                parkingOffsetMaxM, dwellMinFactor, dwellMaxFactor, redLightsPerKm, redLightMax,
                approachRedLightProbability, passByProbability, passByMinM, passByMaxM, passByRedLightProbability,
                passByRedLightMax, swapProbability, probability, duration, signalLossAtStopProbability,
                resendProbability);
    }

    public Conditions withResends(double probability) {
        return new Conditions(gpsNoiseM, jumpProbability, jumpMinM, jumpMaxM, stoppedSpeedNoiseMps,
                parkingOffsetMaxM, dwellMinFactor, dwellMaxFactor, redLightsPerKm, redLightMax,
                approachRedLightProbability, passByProbability, passByMinM, passByMaxM, passByRedLightProbability,
                passByRedLightMax, swapProbability, signalLossProbability, signalLossDuration,
                signalLossAtStopProbability, probability);
    }
}
