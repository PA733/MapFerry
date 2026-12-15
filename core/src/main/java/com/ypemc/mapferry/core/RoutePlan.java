package com.ypemc.mapferry.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** A single provider itinerary. Keep each step's shape separate across transfers and road gaps. */
public final class RoutePlan {
    public enum Mode { DRIVING, TRANSIT, WALKING }
    public enum Vehicle { UNKNOWN, BUS, METRO, TRAM, TRAIN, FERRY, PLANE }
    /** Maneuver entering a step, anchored at the junction with the preceding step. */
    public enum Turn {
        UNKNOWN, STRAIGHT, LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT,
        U_TURN_LEFT, KEEP_LEFT, KEEP_RIGHT, ENTER_ROUNDABOUT, EXIT_ROUNDABOUT, U_TURN
    }
    public static final int MAX_ALTERNATIVES = 3;
    public static final int MAX_VIA_STOPS = 128;
    // AMap may report a one-metre station transfer as a single vertex.
    static final int TRANSFER_POINT_TOLERANCE_METERS = 2;

    public static int maxAlternatives(Provider provider, Mode mode) {
        return provider == Provider.AMAP && mode == Mode.TRANSIT ? 5 : MAX_ALTERNATIVES;
    }

    public static final class Stop {
        /** Empty if the provider supplied only the position or a blank row. */
        public final String name;
        /** Provider GCJ-02 position, or null. Estimated points belong only to the Maps response. */
        public final Coordinates location;

        public Stop(String name, Coordinates location) {
            if (name == null || location != null && location.crs != Coordinates.Crs.GCJ02) {
                throw new IllegalArgumentException("无效的途经站点。");
            }
            this.name = name.trim();
            this.location = location != null && location.latitude == 0 && location.longitude == 0 ? null : location;
        }
    }

    public final Provider provider;
    public final Mode mode;
    public final int distanceMeters;
    public final int durationSeconds;
    public final List<Step> steps;
    /** The provider identified the destination of the final road or walking step. */
    public final boolean arrivalConfirmed;
    /** Estimated end of a leave-now transit trip, in Unix seconds. Zero means unavailable. */
    public final long estimatedArrivalEpochSeconds;

    public RoutePlan(Provider provider, Mode mode, int distanceMeters, int durationSeconds, List<Step> steps) {
        this(provider, mode, distanceMeters, durationSeconds, steps, false);
    }

    public RoutePlan(Provider provider, Mode mode, int distanceMeters, int durationSeconds, List<Step> steps,
                     boolean arrivalConfirmed) {
        this(provider, mode, distanceMeters, durationSeconds, steps, arrivalConfirmed, 0);
    }

    public RoutePlan(Provider provider, Mode mode, int distanceMeters, int durationSeconds, List<Step> steps,
                     boolean arrivalConfirmed, long estimatedArrivalEpochSeconds) {
        if (!Provider.online(provider) || mode == null
                || provider == Provider.OSM && (mode == Mode.TRANSIT || arrivalConfirmed)
                || arrivalConfirmed && mode == Mode.TRANSIT
                || estimatedArrivalEpochSeconds < 0 || estimatedArrivalEpochSeconds > 253402300799L
                || estimatedArrivalEpochSeconds != 0 && mode != Mode.TRANSIT
                || distanceMeters < 0 || durationSeconds < 0 || steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("无效的路线方案。");
        }
        boolean hasMovement = false;
        for (Step step : steps) {
            if (step == null || mode != Mode.TRANSIT && step.mode != mode
                    || step.geometry.size() == 1 && (provider != Provider.AMAP || mode != Mode.TRANSIT)) {
                throw new IllegalArgumentException("无效的路线分段。");
            }
            hasMovement |= step.geometry.size() >= 2;
        }
        if (!hasMovement) throw new IllegalArgumentException("缺少路线形状。");
        this.provider = provider;
        this.mode = mode;
        this.distanceMeters = distanceMeters;
        this.durationSeconds = durationSeconds;
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.arrivalConfirmed = arrivalConfirmed;
        this.estimatedArrivalEpochSeconds = estimatedArrivalEpochSeconds;
    }

    public RoutePlan withEstimatedArrival(long epochSeconds) {
        return new RoutePlan(provider, mode, distanceMeters, durationSeconds, steps, arrivalConfirmed, epochSeconds);
    }

    public RoutePlan withSteps(List<Step> updated) {
        return new RoutePlan(provider, mode, distanceMeters, durationSeconds, updated, arrivalConfirmed,
                estimatedArrivalEpochSeconds);
    }

    public static final class Step {
        public final Mode mode;
        public final String instruction;
        public final Turn turn;
        /** Provider words for entering this road, separate from the action at its far end. */
        public final String enteringInstruction;
        public final List<Coordinates> geometry;
        /** Distance in metres as reported by the provider; -1 if unavailable. */
        public final int distanceMeters;
        /** Add this share of a point-only transfer's total; -1 uses the individual step distance. */
        public final int distanceContributionMeters;
        public final int durationSeconds;
        /** Seconds to add when totaling a transfer, including a block-level duration reported only once. */
        public final int durationContributionSeconds;
        public final String lineName;
        /** Provider-confirmed city and source-specific line identifier. Module-side color matching only. */
        public final String lineCity;
        public final String lineId;
        public final String departureStop;
        public final String arrivalStop;
        public final Vehicle vehicle;
        /** Opaque sRGB from the provider, or -1 when it did not specify a line color. */
        public final int lineColorRgb;
        public final String headsign;
        /** Number of stops until alighting, excluding boarding and including alighting. */
        public final int stopCount;
        /** Ordered intermediate rows, including gaps. The count may also be reported independently. */
        public final List<Stop> viaStops;

        public Step(Mode mode, String instruction, List<Coordinates> geometry) {
            this(mode, instruction, geometry, -1);
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry, int distanceMeters) {
            this(mode, instruction, geometry, "", "", "", distanceMeters);
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry, int distanceMeters, int durationSeconds) {
            this(mode, instruction, geometry, "", "", "", distanceMeters, durationSeconds, Vehicle.UNKNOWN, -1, "", -1);
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry,
                    String lineName, String departureStop, String arrivalStop) {
            this(mode, instruction, geometry, lineName, departureStop, arrivalStop, -1);
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry,
                    String lineName, String departureStop, String arrivalStop, int distanceMeters) {
            this(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters,
                    -1, Vehicle.UNKNOWN, -1, "", -1);
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry,
                    String lineName, String departureStop, String arrivalStop, int distanceMeters,
                    int durationSeconds, Vehicle vehicle, int lineColorRgb, String headsign, int stopCount) {
            this(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters, durationSeconds,
                    vehicle, lineColorRgb, headsign, stopCount, durationSeconds, Collections.emptyList());
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry,
                    String lineName, String departureStop, String arrivalStop, int distanceMeters,
                    int durationSeconds, Vehicle vehicle, int lineColorRgb, String headsign, int stopCount,
                    int durationContributionSeconds, List<Stop> viaStops) {
            this(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters, durationSeconds,
                    vehicle, lineColorRgb, headsign, stopCount, durationContributionSeconds, viaStops, "", "");
        }

        public Step(Mode mode, String instruction, List<Coordinates> geometry,
                    String lineName, String departureStop, String arrivalStop, int distanceMeters,
                    int durationSeconds, Vehicle vehicle, int lineColorRgb, String headsign, int stopCount,
                    int durationContributionSeconds, List<Stop> viaStops, String lineCity, String lineId) {
            this(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters, durationSeconds,
                    vehicle, lineColorRgb, headsign, stopCount, durationContributionSeconds, viaStops, lineCity, lineId,
                    Turn.UNKNOWN, "", -1);
        }

        private Step(Mode mode, String instruction, List<Coordinates> geometry,
                     String lineName, String departureStop, String arrivalStop, int distanceMeters,
                     int durationSeconds, Vehicle vehicle, int lineColorRgb, String headsign, int stopCount,
                     int durationContributionSeconds, List<Stop> viaStops, String lineCity, String lineId, Turn turn,
                     String enteringInstruction, int distanceContributionMeters) {
            this.turn = Objects.requireNonNull(turn);
            this.enteringInstruction = Objects.requireNonNull(enteringInstruction);
            if (distanceMeters < -1 || distanceContributionMeters < -1) throw new IllegalArgumentException("无效的路段距离。");
            if (durationSeconds < -1 || durationContributionSeconds < -1 || stopCount < -1
                    || lineColorRgb < -1 || lineColorRgb > 0xffffff || viaStops.size() > MAX_VIA_STOPS) {
                throw new IllegalArgumentException("无效的路段信息。");
            }
            if (geometry == null || mode == null) throw new IllegalArgumentException("缺少路线分段。");
            List<Coordinates> shape = new ArrayList<>(geometry.size());
            Coordinates previous = null;
            for (Coordinates point : geometry) {
                if (point == null || point.crs != Coordinates.Crs.GCJ02) {
                    throw new IllegalArgumentException("无效的路线坐标。");
                }
                if (previous == null || previous.latitude != point.latitude || previous.longitude != point.longitude) {
                    shape.add(point);
                    previous = point;
                }
            }
            boolean shortTransfer = mode == Mode.WALKING && shape.size() == 1
                    && distanceMeters > 0 && distanceMeters <= TRANSFER_POINT_TOLERANCE_METERS;
            if (!shortTransfer && (shape.size() < 2 || distanceContributionMeters >= 0)) throw new IllegalArgumentException("缺少路线形状。");
            this.mode = mode;
            this.instruction = Objects.requireNonNull(instruction);
            this.geometry = Collections.unmodifiableList(shape);
            this.distanceMeters = distanceMeters;
            this.distanceContributionMeters = distanceContributionMeters;
            this.durationSeconds = durationSeconds;
            this.durationContributionSeconds = durationContributionSeconds;
            this.lineName = Objects.requireNonNull(lineName);
            this.lineCity = Objects.requireNonNull(lineCity);
            this.lineId = Objects.requireNonNull(lineId);
            this.departureStop = Objects.requireNonNull(departureStop);
            this.arrivalStop = Objects.requireNonNull(arrivalStop);
            this.vehicle = Objects.requireNonNull(vehicle);
            this.lineColorRgb = lineColorRgb;
            this.headsign = Objects.requireNonNull(headsign);
            this.stopCount = stopCount;
            this.viaStops = Collections.unmodifiableList(new ArrayList<>(viaStops));
        }

        public Step withLineColor(int rgb) {
            return new Step(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters,
                    durationSeconds, vehicle, rgb, headsign, stopCount, durationContributionSeconds, viaStops, lineCity, lineId, turn, enteringInstruction, distanceContributionMeters);
        }

        public Step withDistanceContribution(int meters) {
            if (distanceContributionMeters == meters) return this;
            return new Step(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters,
                    durationSeconds, vehicle, lineColorRgb, headsign, stopCount, durationContributionSeconds,
                    viaStops, lineCity, lineId, turn, enteringInstruction, meters);
        }

        public Step withTurn(Turn turn) {
            if (this.turn == turn) return this;
            return new Step(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters,
                    durationSeconds, vehicle, lineColorRgb, headsign, stopCount, durationContributionSeconds,
                    viaStops, lineCity, lineId, turn, enteringInstruction, distanceContributionMeters);
        }

        public Step withEnteringInstruction(String words) {
            if (enteringInstruction.equals(words)) return this;
            return new Step(mode, instruction, geometry, lineName, departureStop, arrivalStop, distanceMeters,
                    durationSeconds, vehicle, lineColorRgb, headsign, stopCount, durationContributionSeconds,
                    viaStops, lineCity, lineId, turn, words, distanceContributionMeters);
        }

        /** Estimate the travelled length along the provider's shape only when no distance was supplied. */
        public int displayDistanceMeters() {
            if (distanceMeters >= 0) return distanceMeters;
            double meters = 0;
            for (int i = 1; i < geometry.size(); i++) {
                meters += geometry.get(i - 1).distanceMetersTo(geometry.get(i));
            }
            return (int) Math.min(Integer.MAX_VALUE, Math.round(meters));
        }
    }
}
