package org.moera.node.task;

import java.lang.reflect.InvocationTargetException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Predicate;
import jakarta.inject.Inject;

import org.moera.lib.util.LogUtil;
import org.moera.node.data.PendingJob;
import org.moera.node.data.PendingJobRepository;
import org.moera.node.domain.DomainsConfiguredEvent;
import org.moera.node.global.RequestCounter;
import org.moera.node.util.Transaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class Jobs {

    private static final Logger log = LoggerFactory.getLogger(Jobs.class);

    private final Map<UUID, Job<?, ?>> all = new ConcurrentHashMap<>();
    private final BlockingQueue<Job<?, ?>> pending =
            new PriorityBlockingQueue<>(8, Comparator.comparing(Job::getWaitUntil));
    private final Object initializationMonitor = new Object();

    private volatile boolean initialized = false;

    @Inject
    private ApplicationEventPublisher applicationEventPublisher;

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private PendingJobRepository pendingJobRepository;

    @Inject
    private Transaction tx;

    @Inject
    private ObjectMapper objectMapper;

    @Inject
    @Qualifier("remoteTaskExecutor")
    private TaskExecutor taskExecutor;

    @Inject
    private TaskAutowire taskAutowire;

    @EventListener(DomainsConfiguredEvent.class)
    public void init() {
        synchronized (initializationMonitor) {
            initialized = true;
            initializationMonitor.notifyAll();
        }
        applicationEventPublisher.publishEvent(new JobsManagerInitializedEvent(this));
        load();
    }

    public boolean isReady() {
        return initialized;
    }

    public void waitReady() throws InterruptedException {
        synchronized (initializationMonitor) {
            while (!initialized) {
                initializationMonitor.wait();
            }
        }
    }

    public <P, T extends Job<P, ?>> void run(Class<T> klass, P parameters) {
        run(klass, parameters, null, true);
    }

    public <P, T extends Job<P, ?>> void run(Class<T> klass, P parameters, UUID nodeId) {
        run(klass, parameters, nodeId, true);
    }

    public <P, T extends Job<P, ?>> void runNoPersist(Class<T> klass, P parameters) {
        run(klass, parameters, null, false);
    }

    public <P, T extends Job<P, ?>> void runNoPersist(Class<T> klass, P parameters, UUID nodeId) {
        run(klass, parameters, nodeId, false);
    }

    private <P, T extends Job<P, ?>> void run(Class<T> klass, P parameters, UUID nodeId, boolean persistent) {
        if (!initialized) {
            throw new JobsManagerNotInitializedException();
        }

        T job = createJob(klass);
        if (job == null) {
            throw new IllegalStateException("Cannot create job " + klass.getCanonicalName());
        }

        job.setParameters(parameters);
        job.setJobs(this);

        if (persistent) {
            persistQuietly(job, nodeId);
            if (job.getId() != null) {
                all.put(job.getId(), job);
            }
        }

        if (nodeId != null) {
            taskAutowire.autowireWithoutRequest(job, nodeId);
        } else {
            taskAutowire.autowireWithoutRequestAndDomain(job);
        }
        execute(job);
    }

    public <P, T extends Job<P, ?>> UUID runAfterCommit(Class<T> klass, P parameters) {
        return runAfterCommit(klass, parameters, null);
    }

    public <P, T extends Job<P, ?>> UUID runAfterCommit(Class<T> klass, P parameters, UUID nodeId) {
        if (!initialized) {
            throw new JobsManagerNotInitializedException();
        }

        T job = createJob(klass);
        if (job == null) {
            throw new IllegalStateException("Cannot create job " + klass.getCanonicalName());
        }

        job.setParameters(parameters);
        job.setJobs(this);

        if (nodeId != null) {
            taskAutowire.autowireWithoutRequest(job, nodeId);
        } else {
            taskAutowire.autowireWithoutRequestAndDomain(job);
        }

        UUID id = persist(job, nodeId);
        startAfterCommit(job);
        return id;
    }

    private void startAfterCommit(Job<?, ?> job) {
        if (
            TransactionSynchronizationManager.isActualTransactionActive()
            && TransactionSynchronizationManager.isSynchronizationActive()
        ) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

                @Override
                public void afterCommit() {
                    start(job);
                }

            });
        } else {
            start(job);
        }
    }

    private void start(Job<?, ?> job) {
        if (job.getId() != null) {
            all.put(job.getId(), job);
        }
        execute(job);
    }

    private boolean execute(Job<?, ?> job) {
        if (job.getMaxParallel() > 0 && countParallel(job.getClass()) > job.getMaxParallel()) {
            log.info(
                "Limit of {} parallel jobs is reached, job {} will be postponed",
                job.getMaxParallel(), job.getId()
            );
            rejectedExecution(job);
            return false;
        }

        try {
            taskExecutor.execute(job);
            return true;
        } catch (RejectedExecutionException e) {
            log.info("No space in the executor for job {}, wait a bit", job.getId());
            rejectedExecution(job);
            return false;
        }
    }

    public boolean isRunning(Class<?> klass) {
        return tx.executeRead(() -> pendingJobRepository.countByType(klass.getCanonicalName())) > 0;
    }

    public <P, T extends Job<P, ?>> boolean isRunning(Class<T> klass, Predicate<P> filter) {
        return isRunning(klass, null, filter);
    }

    public <P, T extends Job<P, ?>> boolean isRunning(Class<T> klass, UUID nodeId, Predicate<P> filter) {
        return tx.executeRead(() -> hasMatchingJob(klass, nodeId, filter));
    }

    // Call in the same transaction as runAfterCommit so concurrent submissions see the committed job.
    public <P, T extends Job<P, ?>> boolean isRunningLocked(
        Class<T> klass, UUID nodeId, String identity, Predicate<P> filter
    ) {
        pendingJobRepository.lockSubmission(nodeId + ":" + klass.getCanonicalName() + ":" + identity);
        return hasMatchingJob(klass, nodeId, filter);
    }

    private <P, T extends Job<P, ?>> boolean hasMatchingJob(Class<T> klass, UUID nodeId, Predicate<P> filter) {
        return pendingJobRepository.findParametersByNodeIdAndType(nodeId, klass.getCanonicalName()).stream()
            .anyMatch(parameters -> matchesParameters(klass, parameters, filter));
    }

    public long countParallel(Class<?> klass) {
        long total = all.values().stream().filter(job -> job.getClass().equals(klass)).count();
        long waiting = pending.stream().filter(job -> job.getClass().equals(klass)).count();
        return total - waiting;
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void load() {
        if (!initialized) {
            log.info("Jobs manager is not initialized yet, skipping loading pending jobs");
            return;
        }

        try (var ignored = requestCounter.allot()) {
            log.info("Loading pending jobs");

            Timestamp timestamp = Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS));
            pendingJobRepository.findAllBefore(timestamp).forEach(this::load);
        }
    }

    private void load(PendingJob pendingJob) {
        if (all.containsKey(pendingJob.getId())) {
            return;
        }

        Job<?, ?> job = createJob(pendingJob.getJobType());
        if (job == null) {
            return;
        }

        try {
            job.setParameters(pendingJob.getParameters(), objectMapper);
            if (pendingJob.getState() != null) {
                job.setState(pendingJob.getState(), objectMapper);
            }
        } catch (JacksonException e) {
            log.error("Cannot load a job", e);
        }

        job.setId(pendingJob.getId());
        job.setRetries(pendingJob.getRetries());
        job.setWaitUntil(pendingJob.getWaitUntil() != null ? pendingJob.getWaitUntil().toInstant() : null);
        job.setJobs(this);

        if (pendingJob.getNodeId() != null) {
            taskAutowire.autowireWithoutRequest(job, pendingJob.getNodeId());
        } else {
            taskAutowire.autowireWithoutRequestAndDomain(job);
        }

        all.put(job.getId(), job);
        if (job.getWaitUntil() != null && job.getWaitUntil().isAfter(Instant.now())) {
            pending.add(job);
        } else {
            execute(job);
        }
    }

    private UUID persist(Job<?, ?> job, UUID nodeId) {
        PendingJob pendingJob = new PendingJob();
        pendingJob.setId(UUID.randomUUID());
        pendingJob.setNodeId(nodeId);
        pendingJob.setJobType(job.getClass().getCanonicalName());
        pendingJob.setParameters(objectMapper.writeValueAsString(job.getParameters()));
        pendingJob.setState(job.getState() != null ? objectMapper.writeValueAsString(job.getState()) : null);
        pendingJob = pendingJobRepository.save(pendingJob);
        job.setId(pendingJob.getId());
        return job.getId();
    }

    private void persistQuietly(Job<?, ?> job, UUID nodeId) {
        tx.executeWriteQuietly(
            () -> {
                persist(job, nodeId);
            },
            e -> log.error("Error storing job", e)
        );
    }

    private <P, T extends Job<P, ?>> boolean matchesParameters(
        Class<T> klass, String parameters, Predicate<P> filter
    ) {
        T job = createJob(klass);
        if (job == null) {
            return false;
        }

        try {
            job.setParameters(parameters, objectMapper);
            return filter.test(job.getParameters());
        } catch (JacksonException e) {
            log.error("Cannot load a job", e);
            return false;
        }
    }

    private <T extends Job<?, ?>> T createJob(Class<T> klass) {
        try {
            return klass.getConstructor().newInstance();
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            log.error("Cannot create a job", e);
        } catch (NoSuchMethodException e) {
            log.error("Cannot find a job constructor", e);
        }
        return null;
    }

    private Job<?, ?> createJob(String className) {
        try {
            return createJob((Class<? extends Job<?, ?>>) Class.forName(className));
        } catch (ClassNotFoundException e) {
            log.error("Cannot find a job class", e);
            return null;
        }
    }

    private void update(Job<?, ?> job) {
        if (job.getId() == null) {
            return;
        }
        tx.executeWriteQuietly(
            () -> {
                PendingJob pendingJob = pendingJobRepository.findById(job.getId()).orElse(null);
                if (pendingJob == null) {
                    return;
                }
                pendingJob.setState(job.getState() != null ? objectMapper.writeValueAsString(job.getState()) : null);
                pendingJob.setRetries(job.getRetries());
                pendingJob.setWaitUntil(job.getWaitUntil() != null ? Timestamp.from(job.getWaitUntil()) : null);
                pendingJobRepository.save(pendingJob);
            },
            e -> log.error("Error saving job {}", LogUtil.format(job.getId()), e)
        );
    }

    void done(Job<?, ?> job) {
        if (job.getId() == null) {
            return;
        }
        all.remove(job.getId());
        tx.executeWriteQuietly(
            () -> pendingJobRepository.deleteById(job.getId()),
            e -> log.error("Error deleting job {}", LogUtil.format(job.getId()), e)
        );
    }

    void checkpoint(Job<?, ?> job) {
        update(job);
    }

    void retrying(Job<?, ?> job) {
        if (job.getId() == null || job.getWaitUntil().isBefore(Instant.now().plus(1, ChronoUnit.HOURS))) {
            pending.add(job);
        } else {
            // otherwise, it will be destroyed and reconstructed from the database when retry time arrives
            all.remove(job.getId());
        }
        update(job);
    }

    private void rejectedExecution(Job<?, ?> job) {
        job.setWaitUntil(Instant.now().plus(10, ChronoUnit.SECONDS));
        pending.add(job);
    }

    @Scheduled(fixedDelayString = "PT10S")
    public void restartPending() {
        var job = pending.peek();
        while (job != null && job.getWaitUntil().isBefore(Instant.now())) {
            pending.remove();
            if (!execute(job)) {
                return;
            }
            job = pending.peek();
        }
    }

}
