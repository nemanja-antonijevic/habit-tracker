package com.nantonijevic.habits.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public class Habit {

    private Long id;

    private Long ownerId;

    private Long version;

    private String name;

    private EnumSet<DayOfWeek> scheduledDays = EnumSet.allOf(DayOfWeek.class);

    private int completionCount;

    private boolean archived;

    private int longestStreak;

    private int currentStreak;

    private Instant lastCompletedAt;

    private Instant createdAt;

    protected Habit() {
    }

    public Habit(
        Long ownerId,
        String name,
        Instant createdAt
    ) {
        this.ownerId = Objects.requireNonNull(
            ownerId,
            "ownerId must not be null"
        );
        this.name = name;
        this.createdAt = Objects.requireNonNull(
            createdAt,
            "createdAt must not be null"
        );
    }

    public Long getVersion() {
        return version;
    }

    // Infrastructure hook for persistence adapters that do not manage @Version.
    public void synchronizePersistenceVersion(long persistedVersion) {
        if (persistedVersion < 0) {
            throw new IllegalArgumentException(
                "Persistence version must not be negative"
            );
        }

        this.version = persistedVersion;
    }

    public Long getId() {
        return id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public String getName() {
        return name;
    }

    public EnumSet<DayOfWeek> getScheduledDays() {
        return EnumSet.copyOf(scheduledDays);
    }

    public void setScheduledDays(EnumSet<DayOfWeek> scheduledDays) {
        requireNonEmptySchedule(scheduledDays);
        this.scheduledDays = EnumSet.copyOf(scheduledDays);
    }

    public boolean isArchived() {
        return archived;
    }

    public int getLongestStreak() {
        return longestStreak;
    }

    public int getCurrentStreak() {
        return currentStreak;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getCompletionCount() {
        return completionCount;
    }

    public Instant getLastCompletedAt() {
        return lastCompletedAt;
    }

    public record StreakSnapshot(
        int currentStreak,
        int longestStreak
    ) {
    }

    public record StreakSeries(
        LocalDate start,
        LocalDate end,
        int length,
        boolean current
    ) {
    }

    // Undoes the completion made today (the only one this can undo, per the guards below) and
    // recomputes both currentStreak and longestStreak from the remaining completion history,
    // walking consecutive scheduled days so a gap correctly breaks a run. currentStreak is gated
    // to the live window (latest remaining completion must be today or the previous scheduled day),
    // so an undo that leaves a gap before today yields a current streak of zero while longestStreak
    // still reflects the best past run.
    //
    // Scope: the complete() path remains arithmetic (it is correct there); only this undo path
    // reconstructs from history. A full derived-streak refactor (dropping the stored columns) is
    // out of scope. The Kafka read-side projection is untouched: it heals itself when the latest
    // HabitCompletionStat snapshot is deleted on the uncompleted event.
    public void decrementCompletionCount(
        LocalDate today,
        List<LocalDate> remainingCompletionDates,
        ZoneId zone
    ) {
        decrementCompletionCount(
            today,
            remainingCompletionDates,
            zone,
            Set.of()
        );
    }

    public void decrementCompletionCount(
        LocalDate today,
        List<LocalDate> remainingCompletionDates,
        ZoneId zone,
        Set<LocalDate> skippedDates
    ) {
        Objects.requireNonNull(
            zone,
            "zone must not be null"
        );
        Objects.requireNonNull(
            skippedDates,
            "skippedDates must not be null"
        );

        if (this.archived) {
            throw new InvalidHabitStateException("Cannot uncomplete: archived");
        }

        if (this.completionCount == 0 || this.lastCompletedAt == null) {
            throw new InvalidHabitStateException("Cannot uncomplete: count is already zero");
        }

        LocalDate lastDate = LocalDate.ofInstant(lastCompletedAt, zone);

        if (!lastDate.isEqual(today)) {
            throw new InvalidHabitStateException("Cannot uncomplete: habit was not completed today");
        }

        this.completionCount--;

        StreakSnapshot snapshot =
            calculateStreaks(
                remainingCompletionDates,
                today,
                skippedDates
            );

        if (remainingCompletionDates.isEmpty()) {
            this.lastCompletedAt = null;
        } else {
            LocalDate latestCompletedDate =
                remainingCompletionDates
                    .stream()
                    .max(LocalDate::compareTo)
                    .orElseThrow();

            this.lastCompletedAt =
                latestCompletedDate
                    .atStartOfDay(zone)
                    .toInstant();
        }

        this.currentStreak =
            snapshot.currentStreak();
        this.longestStreak =
            snapshot.longestStreak();
    }

    public StreakSnapshot calculateStreaks(
        List<LocalDate> completionDates,
        LocalDate today,
        Set<LocalDate> skippedDates
    ) {
        List<StreakSeries> series =
            calculateStreakSeries(
                completionDates,
                today,
                skippedDates
            );

        if (series.isEmpty()) {
            return new StreakSnapshot(0, 0);
        }

        int longestStreak =
            series.stream()
                .mapToInt(StreakSeries::length)
                .max()
                .orElseThrow();

        StreakSeries latestSeries =
            series.getLast();

        return new StreakSnapshot(
            latestSeries.current()
                ? latestSeries.length()
                : 0,
            longestStreak
        );
    }

    public List<StreakSeries> calculateStreakSeries(
        List<LocalDate> completionDates,
        LocalDate today,
        Set<LocalDate> skippedDates
    ) {
        Objects.requireNonNull(
            completionDates,
            "completionDates must not be null"
        );
        Objects.requireNonNull(
            today,
            "today must not be null"
        );
        Objects.requireNonNull(
            skippedDates,
            "skippedDates must not be null"
        );

        if (completionDates.isEmpty()) {
            return List.of();
        }

        List<LocalDate> completedDatesAsc =
            completionDates
                .stream()
                .sorted()
                .toList();

        List<StreakSeries> series =
            new ArrayList<>();

        LocalDate start =
            completedDatesAsc.getFirst();
        LocalDate previousDate = start;
        int length = 1;

        for (int index = 1;
             index < completedDatesAsc.size();
             index++) {

            LocalDate completedDate =
                completedDatesAsc.get(index);

            if (isStreakAliveGiven(
                previousDate,
                completedDate,
                skippedDates
            )) {
                length++;
            } else {
                series.add(
                    new StreakSeries(
                        start,
                        previousDate,
                        length,
                        false
                    )
                );

                start = completedDate;
                length = 1;
            }

            previousDate = completedDate;
        }

        boolean current =
            isStreakAliveGiven(
                previousDate,
                today,
                skippedDates
            );

        series.add(
            new StreakSeries(
                start,
                previousDate,
                length,
                current
            )
        );

        return List.copyOf(series);
    }

    public boolean complete(
        LocalDate today,
        ZoneId zone
    ) {
        return complete(
            today,
            zone,
            Set.of()
        );
    }

    public boolean complete(
        LocalDate today,
        ZoneId zone,
        Set<LocalDate> skippedDates
    ) {
        Objects.requireNonNull(
            zone,
            "zone must not be null"
        );
        Objects.requireNonNull(
            skippedDates,
            "skippedDates must not be null"
        );

        if (!isScheduledFor(today)) {
            throw new InvalidHabitStateException(
                "Habit is not scheduled for today."
            );
        }

        if (this.archived) {
            throw new InvalidHabitStateException(
                "Cannot complete: archived"
            );
        }

        if (lastCompletedAt != null) {
            LocalDate lastDate = LocalDate.ofInstant(
                lastCompletedAt,
                zone
            );

            if (lastDate.isEqual(today)) {
                return false;
            }

            if (isStreakAliveGiven(
                lastDate,
                today,
                skippedDates
            )) {
                currentStreak++;
            } else {
                currentStreak = 1;
            }
        } else {
            currentStreak = 1;
        }

        if (currentStreak > longestStreak) {
            longestStreak = currentStreak;
        }

        lastCompletedAt = today
            .atStartOfDay(zone)
            .toInstant();

        completionCount++;
        return true;
    }

    public int effectiveCurrentStreak(
        LocalDate today,
        ZoneId zone
    ) {
        Objects.requireNonNull(zone, "zone must not be null");

        if (lastCompletedAt == null) {
            return 0;
        }

        LocalDate lastCompletedDate =
            lastCompletedAt
                .atZone(zone)
                .toLocalDate();

        if (lastCompletedDate.isEqual(today)
            || lastCompletedDate.isEqual(
            previousScheduledDateBefore(today)
        )) {
            return currentStreak;
        }

        return 0;
    }

    public int liveCurrentStreak(
        LocalDate today,
        ZoneId zone,
        Set<LocalDate> skippedDates
    ) {
        Objects.requireNonNull(today, "today must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        Objects.requireNonNull(skippedDates, "skippedDates must not be null");

        if (lastCompletedAt == null) {
            return 0;
        }

        LocalDate lastCompletedDate = LocalDate.ofInstant(lastCompletedAt, zone);
        return isStreakAliveGiven(lastCompletedDate, today, skippedDates) ? currentStreak : 0;
    }

    public boolean isStreakAtRisk(
        LocalDate today,
        ZoneId zone,
        Set<LocalDate> skippedDates
    ) {
        Objects.requireNonNull(today, "today must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        Objects.requireNonNull(skippedDates, "skippedDates must not be null");

        if (archived
            || !isScheduledFor(today)
            || wasCompletedOn(today, zone)
            || skippedDates.contains(today)
            || currentStreak <= 0
            || lastCompletedAt == null) {
            return false;
        }

        return isStreakAliveGiven(
            LocalDate.ofInstant(lastCompletedAt, zone),
            today,
            skippedDates
        );
    }

    public void validateSkipOn(
        LocalDate date,
        ZoneId zone
    ) {
        Objects.requireNonNull(
            date,
            "date must not be null"
        );
        Objects.requireNonNull(
            zone,
            "zone must not be null"
        );

        if (archived) {
            throw new InvalidHabitStateException(
                "Cannot skip: archived"
            );
        }

        if (!isScheduledFor(date)) {
            throw new InvalidHabitStateException(
                "Habit is not scheduled for skip date."
            );
        }

        if (wasCompletedOn(date, zone)) {
            throw new InvalidHabitStateException(
                "Cannot skip: already completed"
            );
        }
    }

    public void archive() {
        this.archived = true;
    }

    public void unarchive() {
        this.archived = false;
    }

    public boolean isScheduledFor(LocalDate date) {
        return scheduledDays.contains(date.getDayOfWeek());
    }

    public LocalDate previousScheduledDateBefore(LocalDate date) {
        LocalDate candidate = date.minusDays(1);

        while (!isScheduledFor(candidate)) {
            candidate = candidate.minusDays(1);
        }

        return candidate;
    }

    public boolean isStreakAliveGiven(
        LocalDate lastCompletedOn,
        LocalDate today
    ) {
        return isStreakAliveGiven(
            lastCompletedOn,
            today,
            Set.of()
        );
    }

    public boolean isStreakAliveGiven(
        LocalDate lastCompletedOn,
        LocalDate today,
        Set<LocalDate> skippedDates
    ) {
        Objects.requireNonNull(
            lastCompletedOn,
            "lastCompletedOn must not be null"
        );
        Objects.requireNonNull(
            today,
            "today must not be null"
        );
        Objects.requireNonNull(
            skippedDates,
            "skippedDates must not be null"
        );

        if (lastCompletedOn.equals(today)) {
            return true;
        }

        LocalDate scheduledDate =
            previousScheduledDateBefore(today);

        while (scheduledDate.isAfter(lastCompletedOn)) {
            if (!skippedDates.contains(scheduledDate)) {
                return false;
            }

            scheduledDate =
                previousScheduledDateBefore(scheduledDate);
        }

        return scheduledDate.equals(lastCompletedOn);
    }

    private void requireNonEmptySchedule(EnumSet<DayOfWeek> scheduledDays) {
        if (scheduledDays == null || scheduledDays.isEmpty()) {
            throw new IllegalArgumentException("Habit schedule must contain at least one day.");
        }
    }

    public boolean wasCompletedOn(
        LocalDate date,
        ZoneId zone
    ) {
        Objects.requireNonNull(zone, "zone must not be null");

        if (lastCompletedAt == null) {
            return false;
        }

        return LocalDate.ofInstant(
                lastCompletedAt,
                zone
            )
            .isEqual(date);
    }
}
