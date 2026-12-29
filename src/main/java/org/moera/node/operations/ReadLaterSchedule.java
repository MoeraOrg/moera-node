package org.moera.node.operations;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import org.moera.node.data.Story;
import org.moera.node.option.Options;

record ReadLaterSchedule(String mode, Duration after, Duration until, boolean deleteOutdated) {

    private static final double GROWTH_FACTOR = 1.618;

    static ReadLaterSchedule from(Options options) {
        return new ReadLaterSchedule(
            options.getString("read-later.remind.mode"),
            options.getDuration("read-later.remind.after").getDuration(),
            options.getDuration("read-later.remind.until").getDuration(),
            options.getBool("read-later.delete-outdated")
        );
    }

    boolean expired(Story story, Instant now) {
        return !now.isBefore(story.getCreatedAt().toInstant().plus(until));
    }

    void recordReminder(Story story, Instant now) {
        story.setLastRemindedAt(Timestamp.from(now));
        if ("increasing".equals(mode)) {
            story.setReminderStep(story.getReminderStep() + 1);
        }
        schedule(story, now);
    }

    void schedule(Story story, Instant now) {
        if (story.getReminderStep() == null || "fixed".equals(mode)) {
            story.setReminderStep(0);
        }
        Instant deadline = story.getCreatedAt().toInstant().plus(until);
        Instant last = story.getLastRemindedAt() != null
            ? story.getLastRemindedAt().toInstant()
            : story.getCreatedAt().toInstant();
        long interval = switch (mode) {
            case "fixed" -> after.toMillis();
            case "increasing" -> Math.round(after.toMillis() * Math.pow(GROWTH_FACTOR, story.getReminderStep()));
            default -> Long.MAX_VALUE;
        };
        if (
            story.isRemindersEnabled() && now.isBefore(deadline)
            && interval < Duration.between(last, deadline).toMillis()
        ) {
            story.setNextReminderAt(Timestamp.from(last.plusMillis(interval)));
        } else {
            story.setNextReminderAt(deleteOutdated ? Timestamp.from(deadline) : null);
        }
    }

}
