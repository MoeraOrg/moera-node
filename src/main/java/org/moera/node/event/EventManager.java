package org.moera.node.event;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;

import org.moera.lib.node.types.Scope;
import org.moera.lib.util.LogUtil;
import org.moera.node.auth.AuthSecrets;
import org.moera.node.auth.AuthenticationManager;
import org.moera.node.auth.CarteAuthInfo;
import org.moera.node.auth.InvalidTokenException;
import org.moera.node.data.Token;
import org.moera.node.domain.Domains;
import org.moera.node.friends.FriendCache;
import org.moera.node.friends.SubscribedCache;
import org.moera.node.global.RequestCounter;
import org.moera.node.global.UniversalContext;
import org.moera.node.model.event.Event;
import org.moera.node.model.event.PingEvent;
import org.moera.node.model.event.WakeUpEvent;
import org.moera.node.operations.GrantCache;
import org.moera.node.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionConnectEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

@Service
public class EventManager {

    private static final Logger log = LoggerFactory.getLogger(EventManager.class);

    private static final String USER_PREFIX = "/user";
    private static final String EVENT_DESTINATION = "/queue";
    private static final String TOKEN_HEADER = "token";

    private static final Duration EVENT_TTL = Duration.ofMinutes(30);

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private UniversalContext universalContext;

    @Inject
    private Domains domains;

    @Inject
    @Lazy
    private SimpMessagingTemplate messagingTemplate;

    @Inject
    private AuthenticationManager authenticationManager;

    @Inject
    private FriendCache friendCache;

    @Inject
    private SubscribedCache subscribedCache;

    @Inject
    private GrantCache grantCache;

    private final Map<String, EventSubscriber> subscribers = new ConcurrentHashMap<>();
    private final List<EventPacket> queue = new ArrayList<>();
    private final long startedAt = Instant.now().getEpochSecond();
    private int lastOrdinal = 0;
    private final ReadWriteLock eventsLock = new ReentrantReadWriteLock();
    private final Object deliverySignal = new Object();
    private boolean deliveryPending;

    @EventListener(SessionConnectEvent.class)
    public void sessionConnect(SessionConnectEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        if (accessor.getHost() == null) {
            log.debug("Ignoring session {} without a host", accessor.getSessionId());
            return;
        }
        UUID nodeId = domains.getDomainNodeId(accessor.getHost());
        nodeId = nodeId != null ? nodeId : domains.getDomainNodeId(Domains.DEFAULT_DOMAIN);
        universalContext.associate(nodeId);

        AuthSecrets secrets = new AuthSecrets(accessor.getFirstNativeHeader(TOKEN_HEADER));
        long adminScope = 0;
        long clientScope = 0;
        String clientName = null;
        String[] friendGroups = null;
        boolean subscribedToClient = false;
        try {
            Token token = authenticationManager.getToken(secrets.token(), nodeId);
            if (token != null) {
                adminScope = token.getAuthScope() != 0 ? token.getAuthScope() : Scope.ALL.getMask();
                clientScope = adminScope;
                clientName = universalContext.nodeName();
            } else if (secrets.carte() != null) {
                CarteAuthInfo carteAuthInfo = authenticationManager.getCarte(secrets.carte(), getRemoteAddress(accessor));
                if (carteAuthInfo != null) {
                    clientName = carteAuthInfo.clientName();
                    clientScope = carteAuthInfo.clientScope();
                    friendGroups = friendCache.getClientGroupIds(clientName);
                    subscribedToClient = subscribedCache.isSubscribed(clientName);
                    adminScope = carteAuthInfo.adminScope();
                    adminScope &= grantCache.get(universalContext.nodeId(), clientName);
                    if (Objects.equals(clientName, universalContext.nodeName())) {
                        adminScope |= clientScope & Scope.VIEW_ALL.getMask();
                    }
                }
            }
        } catch (InvalidTokenException | UnknownHostException e) {
            // Ignore, the client will detect the problem from REST API requests
        }
        log.info("Session connect, id = {} clientName = {}", accessor.getSessionId(), LogUtil.format(clientName));

        EventSubscriber subscriber = new EventSubscriber();
        subscriber.setNodeId(nodeId);
        subscriber.setOptions(domains.getDomainOptionsOrDefault(nodeId));
        subscriber.setSessionId(accessor.getSessionId());
        subscriber.setAdminScope(adminScope);
        subscriber.setClientScope(clientScope);
        subscriber.setClientName(clientName);
        subscriber.setSubscribedToClient(subscribedToClient);
        subscriber.setFriendGroups(friendGroups);
        subscribers.put(accessor.getSessionId(), subscriber);
    }

    private InetAddress getRemoteAddress(StompHeaderAccessor accessor) throws UnknownHostException {
        String address = "127.0.0.1";
        if (accessor.getSessionAttributes() != null) {
            Object ip = accessor.getSessionAttributes().get("ip");
            if (ip != null) {
                address = ip.toString();
            }
            address = Util.startWithNoSlash(address); // Don't understand why '/' is here
        }
        return InetAddress.getByName(address);
    }

    void subscribed(StompHeaderAccessor accessor) {
        String destination = accessor.getFirstNativeHeader(SimpMessageHeaderAccessor.ORIGINAL_DESTINATION);
        if (!(USER_PREFIX + EVENT_DESTINATION).equals(destination)) {
            return;
        }

        SeenHeader.Details seen = SeenHeader.parse(accessor);
        initLoggingDomain(accessor.getSessionId());
        log.info(
            "Session subscribed, id = {} seen = {}/{}",
            accessor.getSessionId(),
            LogUtil.format(seen.queueStartedAt()),
            LogUtil.format(seen.lastEvent())
        );

        EventSubscriber subscriber = subscribers.get(accessor.getSessionId());
        if (subscriber == null) {
            return;
        }
        eventsLock.writeLock().lock();
        try {
            purge();
            if (seen.queueStartedAt() == null || seen.lastEvent() == null) {
                subscriber.setLastEventSeen(lastOrdinal);
            } else if (seen.queueStartedAt() != startedAt || seen.lastEvent() > lastOrdinal) {
                // Even the beginning of this queue is past the client's recoverable history.
                subscriber.setLastEventSeen(-1);
            } else {
                subscriber.setLastEventSeen(seen.lastEvent());
            }
            subscriber.setSubscribed(true);
        } finally {
            eventsLock.writeLock().unlock();
        }
        retryDelivery();
    }

    String currentSeen() {
        eventsLock.readLock().lock();
        try {
            return startedAt + "," + lastOrdinal;
        } finally {
            eventsLock.readLock().unlock();
        }
    }

    @EventListener(SessionUnsubscribeEvent.class)
    public void unsubscribed(SessionUnsubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        if (!(USER_PREFIX + EVENT_DESTINATION).equals(accessor.getDestination())) {
            return;
        }
        initLoggingDomain(accessor.getSessionId());
        subscribers.remove(accessor.getSessionId());
        log.info("Session unsubscribed, id = {}", accessor.getSessionId());
    }

    @EventListener(SessionDisconnectEvent.class)
    public void disconnect(SessionDisconnectEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        initLoggingDomain(accessor.getSessionId());
        subscribers.remove(accessor.getSessionId());
        log.info("Session disconnected, id = {}", accessor.getSessionId());
    }

    private void initLoggingDomain(String sessionId) {
        EventSubscriber subscriber = subscribers.get(sessionId);
        if (subscriber != null) {
            MDC.put("domain", domains.getDomainEffectiveName(subscriber.getNodeId()));
        }
    }

    @PostConstruct
    public void init() {
        Thread.ofPlatform().name("eventDelivery").daemon().start(() -> {
            while (true) {
                try {
                    synchronized (deliverySignal) {
                        while (!deliveryPending) {
                            deliverySignal.wait();
                        }
                        deliveryPending = false;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                deliver();
            }
        });
    }

    private void purge() {
        long boundary = Instant.now().minus(EVENT_TTL).getEpochSecond();
        queue.removeIf(packet -> packet.getSentAt() < boundary);
    }

    public void send(UUID nodeId, Event event) {
        send(nodeId, null, event);
    }

    public void send(UUID nodeId, String clientId, Event event) {
        MDC.put("domain", domains.getDomainEffectiveName(nodeId));
        log.info("Event arrived: {} for {}", event.toLogMessage(), event.getFilter());

        eventsLock.writeLock().lock();
        try {
            purge();
            queue.add(createPacket(nodeId, clientId, ++lastOrdinal, event));
        } finally {
            eventsLock.writeLock().unlock();
        }
        retryDelivery();
    }

    private EventPacket createPacket(UUID nodeId, String clientId, int ordinal, Event event) {
        EventPacket packet = new EventPacket();
        packet.setNodeId(nodeId);
        packet.setQueueStartedAt(startedAt);
        packet.setOrdinal(ordinal);
        packet.setSentAt(Instant.now().getEpochSecond());
        packet.setCid(clientId);
        packet.setEvent(event);
        return packet;
    }

    @Scheduled(fixedDelayString = "PT1M", scheduler = "eventScheduler")
    public void everyMinute() {
        try (var ignored = requestCounter.allot()) {
            log.debug("Retrying event delivery");

            retryDelivery();
            pingAll();
        }
    }

    private void retryDelivery() {
        synchronized (deliverySignal) {
            deliveryPending = true;
            deliverySignal.notifyAll();
        }
    }

    private void pingAll() {
        Set<UUID> nodeIds = subscribers.values().stream()
            .filter(EventSubscriber::isSubscribed)
            .map(EventSubscriber::getNodeId)
            .collect(Collectors.toSet());
        nodeIds.forEach(nodeId -> send(nodeId, new PingEvent()));
    }

    private void deliver() {
        log.debug("Delivery of events");

        eventsLock.readLock().lock();
        try {
            subscribers.values().stream()
                .filter(EventSubscriber::isSubscribed)
                .filter(sub -> sub.getLastEventSeen() < lastOrdinal)
                .forEach(this::deliver);
        } finally {
            eventsLock.readLock().unlock();
        }
    }

    private void deliver(EventSubscriber subscriber) {
        initLoggingDomain(subscriber.getSessionId());
        log.debug("Delivering events to {}", subscriber.getSessionId());

        SimpMessageHeaderAccessor headerAccessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headerAccessor.setSessionId(subscriber.getSessionId());
        MessageHeaders headers = headerAccessor.getMessageHeaders();

        int beforeFirst = queue.isEmpty() ? lastOrdinal : queue.getFirst().getOrdinal() - 1;
        try {
            if (subscriber.getLastEventSeen() < beforeFirst) {
                EventPacket wakeUp = createPacket(subscriber.getNodeId(), null, beforeFirst, new WakeUpEvent());
                sendPacket(subscriber, headers, wakeUp);
            }
            for (int i = subscriber.getLastEventSeen() - beforeFirst; i < queue.size(); i++) {
                EventPacket packet = queue.get(i);
                if (
                    !Objects.equals(packet.getNodeId(), subscriber.getNodeId())
                    || !packet.getEvent().isPermitted(subscriber)
                ) {
                    subscriber.setLastEventSeen(packet.getOrdinal());
                    continue;
                }
                EventPacket deliveryPacket = packet.copy();
                deliveryPacket.getEvent().protect(subscriber);
                sendPacket(subscriber, headers, deliveryPacket);
            }
        } catch (MessagingException e) {
            log.error("Error sending event", e);
        }
    }

    private void sendPacket(EventSubscriber subscriber, MessageHeaders headers, EventPacket packet) {
        log.debug("Sending event {}: {}", packet.getOrdinal(), packet.getEvent().getType());
        messagingTemplate.convertAndSendToUser(subscriber.getSessionId(), EVENT_DESTINATION, packet, headers);
        subscriber.setLastEventSeen(packet.getOrdinal());
    }

}
