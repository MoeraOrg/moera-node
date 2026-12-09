package org.moera.node.domain;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.moera.node.config.Config;
import org.moera.node.data.Domain;
import org.moera.node.data.DomainRepository;
import org.moera.node.data.OptionRepository;
import org.moera.node.option.OptionsMetadata;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DomainsTest {

    @Test
    void findsOptionsOnlyForTheRequestedNode() throws Exception {
        UUID defaultId = UUID.randomUUID();
        UUID hostedId = UUID.randomUUID();
        var domains = new Domains();
        var config = mock(Config.class);
        when(config.getDomain()).thenReturn("default.example");
        var domainRepository = mock(DomainRepository.class);
        when(domainRepository.count()).thenReturn(2L);
        when(domainRepository.findAll()).thenReturn(List.of(
            new Domain(Domains.DEFAULT_DOMAIN, defaultId),
            new Domain("hosted.example", hostedId)
        ));
        ReflectionTestUtils.setField(domains, "config", config);
        ReflectionTestUtils.setField(domains, "domainRepository", domainRepository);
        ReflectionTestUtils.setField(domains, "optionRepository", mock(OptionRepository.class));
        ReflectionTestUtils.setField(domains, "optionsMetadata", mock(OptionsMetadata.class));
        ReflectionTestUtils.setField(domains, "applicationEventPublisher", mock(ApplicationEventPublisher.class));
        domains.load();

        UUID unknownId = UUID.randomUUID();
        assertEquals(hostedId, domains.getDomainOptions(hostedId).nodeId());
        assertEquals(defaultId, domains.getDomainOptions(defaultId).nodeId());
        assertNull(domains.getDomainOptions(unknownId));
        assertEquals(defaultId, domains.getDomainOptionsOrDefault(unknownId).nodeId());
        assertEquals(hostedId, domains.getDomainOptions("hosted.example").nodeId());
        assertNull(domains.getDomainOptions("unknown.example"));
        assertEquals(defaultId, domains.getDomainOptionsOrDefault("unknown.example").nodeId());
    }

}
