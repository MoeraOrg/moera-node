package org.moera.node.operations;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.node.data.Story;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ReadLaterScheduleTest {

    private static final Instant SAVED = Instant.parse("2026-01-01T00:00:00Z");
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration DAY = Duration.ofDays(1);

    private final Story story = new Story();

    ReadLaterScheduleTest() {
        story.setCreatedAt(Timestamp.from(SAVED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"fixed", "increasing"})
    void firstReminderIsRelativeToSavingEvenWhenPublicationWasBackdated(String mode) {
        story.setPublishedAt(Timestamp.from(SAVED.minus(DAY)));
        new ReadLaterSchedule(mode, HOUR, DAY, false).schedule(story, SAVED);
        assertEquals(Timestamp.from(SAVED.plus(HOUR)), story.getNextReminderAt());
        assertEquals(0, story.getReminderStep());
    }

    @Test
    void onlyPublishedRemindersAdvanceTheStepEvenWhenDelayed() {
        Instant last = SAVED.plus(Duration.ofHours(4));
        var schedule = new ReadLaterSchedule("increasing", HOUR, DAY, false);
        schedule.schedule(story, SAVED);
        schedule.recordReminder(story, SAVED.plus(HOUR));
        schedule.recordReminder(story, last);
        assertEquals(2, story.getReminderStep());
        assertEquals(Timestamp.from(last.plusMillis(9_424_526)), story.getNextReminderAt());
    }

    @Test
    void onlyAutoDeletionRequiresAReminderBeyondTheLastRegularInterval() {
        Instant last = SAVED.plus(DAY).minus(HOUR);
        story.setLastRemindedAt(Timestamp.from(last));
        new ReadLaterSchedule("fixed", HOUR, DAY, false).schedule(story, last);
        assertNull(story.getNextReminderAt());
        new ReadLaterSchedule("fixed", HOUR, DAY, true).schedule(story, last);
        assertEquals(Timestamp.from(SAVED.plus(DAY)), story.getNextReminderAt());
    }

    @Test
    void fixedIntervalsResetTheStepAndGrowthRestartsAtTheInitialInterval() {
        var growing = new ReadLaterSchedule("increasing", HOUR, DAY, false);
        var fixed = new ReadLaterSchedule("fixed", HOUR, DAY, false);
        growing.schedule(story, SAVED);
        growing.recordReminder(story, SAVED.plus(HOUR));
        fixed.schedule(story, SAVED.plus(HOUR));
        assertEquals(0, story.getReminderStep());
        for (int i = 2; i <= 10; i++) {
            fixed.recordReminder(story, SAVED.plus(Duration.ofHours(i)));
        }
        assertEquals(0, story.getReminderStep());

        growing.schedule(story, SAVED.plus(Duration.ofHours(10)));
        Instant next = SAVED.plus(Duration.ofHours(11));
        assertEquals(Timestamp.from(next), story.getNextReminderAt());
        growing.recordReminder(story, next);
        assertEquals(1, story.getReminderStep());
        assertEquals(Timestamp.from(next.plusMillis(5_824_800)), story.getNextReminderAt());
    }

    @Test
    void noLateReminderAfterExpirationUnlessDeleting() {
        Instant now = SAVED.plus(DAY);
        new ReadLaterSchedule("fixed", HOUR, DAY, false).schedule(story, now);
        assertNull(story.getNextReminderAt());
        new ReadLaterSchedule("none", HOUR, DAY, true).schedule(story, now);
        assertEquals(Timestamp.from(now), story.getNextReminderAt());
    }

}
