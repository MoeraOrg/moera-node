package org.moera.node.operations;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.inject.Inject;

import org.moera.node.data.Feed;
import org.moera.node.data.Story;
import org.moera.node.data.StoryRepository;
import org.moera.node.domain.Domains;
import org.moera.node.global.RequestCounter;
import org.moera.node.global.UniversalContext;
import org.moera.node.liberin.model.StoryDeletedLiberin;
import org.moera.node.liberin.model.StoryUpdatedLiberin;
import org.moera.node.option.Options;
import org.moera.node.util.Transaction;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ReadLaterOperations {

    private static final Logger log = LoggerFactory.getLogger(ReadLaterOperations.class);

    private static final int BATCH_SIZE = 100;

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private Domains domains;

    @Inject
    private UniversalContext universalContext;

    @Inject
    private StoryRepository storyRepository;

    @Inject
    private StoryOperations storyOperations;

    @Inject
    private Transaction tx;

    private Map<UUID, ReadLaterSchedule> schedules = Map.of();

    public void updateReminders(Story story, boolean enabled) {
        if (Feed.READ_LATER.equals(story.getFeedName()) && story.isRemindersEnabled() != enabled) {
            story.setRemindersEnabled(enabled);
            ReadLaterSchedule.from(universalContext.getOptions()).schedule(story, Instant.now());
            universalContext.send(new StoryUpdatedLiberin(story.getId()));
        }
    }

    @Scheduled(fixedDelayString = "PT5M")
    public void remind() {
        try (var ignored = requestCounter.allot()) {
            Map<UUID, ReadLaterSchedule> updated = new HashMap<>();
            for (String domainName : domains.getWarmDomainNames()) {
                Options options = domains.getDomainOptions(domainName);
                if (options == null) {
                    continue;
                }
                universalContext.associate(options.nodeId());
                try {
                    var schedule = ReadLaterSchedule.from(options);
                    scheduleReminders(schedule);
                    updated.put(universalContext.nodeId(), schedule);
                    boolean more;
                    do {
                        more = tx.executeWrite(() -> remindBatch(schedule));
                    } while (more);
                } catch (RuntimeException e) {
                    log.error("Cannot process Read Later reminders for {}", domainName, e);
                }
            }
            schedules = updated;
        }
    }

    private void scheduleReminders(ReadLaterSchedule schedule) {
        // Compare effective values so changes to defaults and restarts also trigger a full recalculation.
        boolean rescheduleAll = !schedule.equals(schedules.get(universalContext.nodeId()));
        Long cursor = Long.MIN_VALUE;
        do {
            long afterMoment = cursor;
            cursor = tx.executeWrite(() -> {
                List<Story> stories = storyRepository.findReadLaterToSchedule(
                    universalContext.nodeId(), rescheduleAll, afterMoment, PageRequest.ofSize(BATCH_SIZE)
                );
                Instant now = Instant.now();
                stories.forEach(story -> schedule.schedule(story, now));
                return stories.size() == BATCH_SIZE ? stories.getLast().getMoment() : null;
            });
        } while (cursor != null);
    }

    private boolean remindBatch(ReadLaterSchedule schedule) {
        List<Story> stories = storyRepository.findDueReadLaterForUpdate(
            universalContext.nodeId(), Util.now(), PageRequest.ofSize(BATCH_SIZE)
        );
        for (Story story : stories) {
            Instant now = Instant.now();
            boolean expired = schedule.expired(story, now);
            if (expired && !schedule.deleteOutdated()) {
                story.setNextReminderAt(null);
                continue;
            }

            Integer reminderStep = story.getReminderStep();
            storyOperations.publishReminder(story, expired);
            if (expired) {
                storyOperations.delete(story);
                universalContext.send(new StoryDeletedLiberin(story));
            } else {
                schedule.recordReminder(story, now);
            }
            log.info(
                "Added read-later reminder to news (storyId = {}, publishedAt = {}, reminderStep = {}, deleted = {})",
                story.getId(),
                story.getPublishedAt(),
                reminderStep,
                expired
            );
        }
        return stories.size() == BATCH_SIZE;
    }

}
