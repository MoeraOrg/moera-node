WITH email_languages AS (
    SELECT DISTINCT d.node_id, coalesce(o.value, od.value) AS preferred
    FROM domains d
    LEFT JOIN options o ON o.node_id = d.node_id AND o.name = 'email.language'
    LEFT JOIN option_defaults od ON od.name = 'email.language'
)
INSERT INTO options (id, node_id, name, value)
SELECT uuid_generate_v4(), node_id, setting.name, setting.value
FROM email_languages
CROSS JOIN LATERAL (
    VALUES
        ('recommendations.language.preferred', preferred),
        ('recommendations.language.accepted', 'en,' || preferred)
) AS setting(name, value)
WHERE preferred <> 'en';

INSERT INTO domain_upgrades (id, upgrade_type, node_id)
SELECT nextval('domain_upgrades_seq'), 10, node_id
FROM (SELECT DISTINCT node_id FROM domains) d;
