package org.moera.node.api.pushrelay;

import java.security.interfaces.ECPrivateKey;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;

import org.moera.lib.crypto.CryptoUtil;
import org.moera.lib.jsonrpc.OkHttpJsonRpcFetcher;
import org.moera.lib.node.Fingerprints;
import org.moera.lib.node.types.FeedWithStatus;
import org.moera.lib.node.types.PushContent;
import org.moera.lib.node.types.PushContentType;
import org.moera.lib.pushrelay.PushRelay;
import org.moera.lib.pushrelay.PushRelayApiException;
import org.moera.lib.pushrelay.PushRelayError;
import org.moera.lib.util.LogUtil;
import org.moera.node.config.Config;
import org.moera.node.data.Feed;
import org.moera.node.domain.Domains;
import org.moera.node.option.Options;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class FcmRelay {

    private static final Logger log = LoggerFactory.getLogger(FcmRelay.class);

    private PushRelay service;
    private final BlockingQueue<RelayPacket> queue = new LinkedBlockingQueue<>();

    private final Map<UUID, Map<String, FeedNumbers>> lastFeedNumbers = new WeakHashMap<>();

    @Inject
    private Config config;

    @Inject
    private Domains domains;

    @PostConstruct
    public void init() {
        service = new PushRelay(new OkHttpJsonRpcFetcher(config.getFcmRelay()));

        Thread.ofPlatform().name("fcmDelivery").daemon().start(this::deliver);
    }

    private void deliver() {
        try {
            while (true) {
                RelayPacket packet = queue.take();
                if (!isDuplicate(packet.nodeId(), packet.pushContent())) {
                    deliver(packet.nodeId(), packet.pushContent());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void deliver(UUID nodeId, PushContent content) throws InterruptedException {
        Options options = domains.getDomainOptions(nodeId);
        if (options == null) {
            return;
        }
        String nodeName = options.nodeName();
        log.info(
            "Sending {} to the FCM relay to the clients of node {} ({})",
            LogUtil.format(content.getType().getValue()), LogUtil.format(nodeId), LogUtil.format(nodeName)
        );

        int retry = 0;
        do {
            if (retry > 0) {
                log.info("Retries left: {}", retry);
            }
            long now = Instant.now().getEpochSecond();
            byte[] signature = getSignature(options, now);

            try {
                switch (content.getType()) {
                    case FEED_UPDATED -> {
                        service.feedStatus(
                            content.getFeedStatus().getFeedName(),
                            content.getFeedStatus().getNotViewed(),
                            content.getFeedStatus().getNotViewedMoment(),
                            nodeName,
                            now,
                            signature
                        );
                        saveFeedNumbers(nodeId, content.getFeedStatus());
                    }
                    case STORY_ADDED ->
                        service.storyAdded(content.getStory(), nodeName, now, signature);
                    case STORY_DELETED ->
                        service.storyDeleted(content.getId(), nodeName, now, signature);
                }
                retry = 0;
            } catch (PushRelayApiException e) {
                log.error("RPC error {} returned from FCM relay call", e.getRpcCode());
                switch (e.getRpcCode()) {
                    case PushRelayError.NODE_NAME_UNKNOWN -> {
                        // Maybe a temporary error
                        if (retry == 0) {
                            retry = 3;
                        }
                    }
                    case PushRelayError.NO_CLIENTS -> options.set("push-relay.fcm.active", false);
                }
            } catch (Exception e) {
                log.error("Error sending to the FCM relay: {}", e.getMessage());
                log.debug("Error sending to the FCM relay", e);
                if (retry == 0) {
                    retry = 20;
                }
            }

            retry--;
            if (retry > 0) {
                Thread.sleep(90000);
            } else if (retry == 0) {
                log.error("Permanent error from the FCM relay, giving up");
            }
        } while (retry > 0);
    }

    private byte[] getSignature(Options options, long signedAt) {
        ECPrivateKey signingKey = (ECPrivateKey) options.getPrivateKey("profile.signing-key");
        byte[] fingerprint = Fingerprints.pushRelayMessage(Util.toTimestamp(signedAt));
        return CryptoUtil.sign(fingerprint, signingKey);
    }

    private boolean isDuplicate(UUID nodeId, PushContent content) {
        if (content.getType() != PushContentType.FEED_UPDATED) {
            return false;
        }
        FeedWithStatus feedStatus = content.getFeedStatus();
        Map<String, FeedNumbers> nodeFeedNumbers = lastFeedNumbers.get(nodeId);
        return nodeFeedNumbers != null
            && Objects.equals(
                nodeFeedNumbers.get(feedStatus.getFeedName()),
                new FeedNumbers(feedStatus.getNotViewed(), feedStatus.getNotViewedMoment())
            );
    }

    private void saveFeedNumbers(UUID nodeId, FeedWithStatus feedStatus) {
        lastFeedNumbers.computeIfAbsent(nodeId, ignored -> new HashMap<>()).put(
            feedStatus.getFeedName(), new FeedNumbers(feedStatus.getNotViewed(), feedStatus.getNotViewedMoment())
        );
    }

    public void register(String clientId, String nodeName, String lang, long signedAt, byte[] signature) {
        service.register(clientId, nodeName, lang, signedAt, signature);
    }

    public void send(UUID nodeId, PushContent pushContent) {
        log.debug(
            "Called send(nodeId = {}, pushContent.type = {}, pushContent.feedName = {})",
            LogUtil.format(nodeId),
            LogUtil.format(pushContent.getType().getValue()),
            LogUtil.format(pushContent.getFeedStatus() != null ? pushContent.getFeedStatus().getFeedName() : null)
        );
        if (
            pushContent.getType() == PushContentType.FEED_UPDATED
            && !Objects.equals(pushContent.getFeedStatus().getFeedName(), Feed.NEWS)
            && !Objects.equals(pushContent.getFeedStatus().getFeedName(), Feed.EXPLORE)
        ) {
            return;
        }

        Options options = domains.getDomainOptions(nodeId);
        if (options != null && options.getBool("push-relay.fcm.active")) {
            boolean success = queue.offer(new RelayPacket(nodeId, pushContent));
            if (!success) {
                log.warn("Failed to send to node {}", LogUtil.format(nodeId));
            }
        }
    }

    private record RelayPacket(UUID nodeId, PushContent pushContent) {
    }

    private record FeedNumbers(int notViewed, Long notViewedMoment) {
    }

}
