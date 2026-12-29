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
                UUID nodeId = options.nodeId();
                universalContext.associate(nodeId);
                try {
                    var schedule = ReadLaterSchedule.from(options);
                    scheduleReminders(nodeId, schedule);
                    updated.put(nodeId, schedule);
                    boolean more;
                    do {
                        more = tx.executeWrite(() -> remindBatch(nodeId, schedule));
                    } while (more);
                } catch (RuntimeException e) {
                    log.error("Cannot process Read Later reminders for {}", domainName, e);
                }
            }
            schedules = updated;
        }
    }

    private void scheduleReminders(UUID nodeId, ReadLaterSchedule schedule) {
        // Compare effective values so changes to defaults and restarts also trigger a full recalculation.
        boolean rescheduleAll = !schedule.equals(schedules.get(nodeId));
        Long cursor = Long.MIN_VALUE;
        do {
            long afterMoment = cursor;
            cursor = tx.executeWrite(() -> {
                List<Story> stories = storyRepository.findReadLaterToSchedule(
                    nodeId, rescheduleAll, afterMoment, PageRequest.ofSize(BATCH_SIZE)
                );
                Instant now = Instant.now();
                stories.forEach(story -> schedule.schedule(story, now));
                return stories.size() == BATCH_SIZE ? stories.getLast().getMoment() : null;
            });
        } while (cursor != null);
    }

    private boolean remindBatch(UUID nodeId, ReadLaterSchedule schedule) {
        List<Story> stories = storyRepository.findDueReadLaterForUpdate(
            nodeId, Util.now(), PageRequest.ofSize(BATCH_SIZE)
        );
        for (Story story : stories) {
            Instant now = Instant.now();
            boolean expired = schedule.expired(story, now);
            if (expired && !schedule.deleteOutdated()) {
                story.setNextReminderAt(null);
                continue;
            }

            storyOperations.publishReminder(story, expired);
            if (expired) {
                storyOperations.delete(story);
                universalContext.send(new StoryDeletedLiberin(story));
            } else {
                schedule.recordReminder(story, now);
            }
        }
        return stories.size() == BATCH_SIZE;
    }

}
